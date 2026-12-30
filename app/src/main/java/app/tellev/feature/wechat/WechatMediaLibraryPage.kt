@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package app.tellev.feature.wechat

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.tellev.LocalTellevGraph
import app.tellev.R
import app.tellev.core.i18n.S
import app.tellev.core.i18n.UiStrings
import app.tellev.core.media.MEDIA_TYPE_IMAGE
import app.tellev.core.media.MEDIA_TYPE_VIDEO
import app.tellev.core.media.MediaGenStatus
import app.tellev.core.media.MediaRecord
import app.tellev.core.wechat.WechatData
import app.tellev.core.wechat.WechatMediaLibrary
import app.tellev.core.wechat.WechatMediaFiles
import app.tellev.core.wechat.WxChat
import app.tellev.core.wechat.WxMomentPost
import coil.compose.SubcomposeAsyncImage
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/**
 * 发现 · 媒体库：当前正文会话的聊天 / 视频通话 / 朋友圈图片视频与正文生成的图片视频，
 * 加上「该角色卡所有会话」的头像，一处浏览、删除、设为头像。
 *
 * 页面结构与朋友圈一致：一个 LazyColumn，封面（最新 6 张磨砂拼图）→ 吸顶分类胶囊 →
 * 网格；顶栏是浮层，滚过封面后转实底。多选是长按或右上「选择」进入，底部浮一条
* 半透明删除条。头像可跨会话汇总（[WechatViewModel.refreshMediaAvatars]），点开
 * 可设为任一联系人的头像或「我」的头像。
 */
private const val ML_TAB_ALL = "all"
private const val ML_TAB_STORY = "story"
private const val ML_TAB_AVATAR = "avatar"
private const val ML_TAB_SINGLE = "single"
private const val ML_TAB_GROUP = "group"
private const val ML_TAB_MOMENTS = "moments"

@Composable
internal fun WechatMediaLibraryPage(
    viewModel: WechatViewModel,
    data: WechatData,
/** 插件路由传入的相册快照；为空时回落到 ViewModel 的媒体流（普通页面打开）。 */
    album: app.tellev.core.plugin.capabilities.Gallery.Album? = null,
    /** 插件路由的删除实现（走后端能力校验）；为空时直接走 ViewModel。 */
    deleteMedia: ((List<WechatMediaLibrary.WxMediaEntry>) -> Unit)? = null,
    onBack: () -> Unit,
) {
    val graph = LocalTellevGraph.current
    val dataRoot = remember(graph) { graph.dataStore.layout.root.toFile() }
    val context = LocalContext.current
    val sessionId by viewModel.sessionId.collectAsState()
val vmAlbum by viewModel.mediaAvatars.collectAsState()
    val storyAlbum by viewModel.mediaStory.collectAsState()
    val clipboard = LocalClipboardManager.current
    LaunchedEffect(Unit) {
        if (album == null) {
            viewModel.refreshMediaAvatars()
            viewModel.refreshStoryMedia()
        }
    }

    val storyFloors = album?.floors ?: storyAlbum.floors
    val storyEntries = remember(storyFloors) { storyFloors.flatMap { it.entries } }
    val wechatMedia = remember(data, sessionId) {
        WechatMediaLibrary.collectSession(data, sessionId.orEmpty(), "")
    }
    val media = remember(album, wechatMedia, storyEntries) {
        if (album != null) {
            album.entries.filterNot { it.isAvatar }.distinctBy { it.path }
        } else {
            (wechatMedia + storyEntries).distinctBy { it.path }
        }
    }
    val avatars = remember(album, vmAlbum) {
        if (album != null) album.entries.filter { it.isAvatar } else vmAlbum.entries
    }
    val avatarScanning = album?.loading ?: vmAlbum.loading
    val entriesByPath = remember(media, avatars) { (media + avatars).associateBy { it.path } }

    var tab by rememberSaveable { mutableStateOf(ML_TAB_ALL) }
    var selectedSingleId by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedGroupId by rememberSaveable { mutableStateOf<String?>(null) }
    var selecting by rememberSaveable { mutableStateOf(false) }
    var selection by remember { mutableStateOf<Set<String>>(emptySet()) }
    var previewPath by remember { mutableStateOf<String?>(null) }
    var actionPath by remember { mutableStateOf<String?>(null) }
    var pickerPath by remember { mutableStateOf<String?>(null) }
    var cropJob by remember { mutableStateOf<AvatarCropJob?>(null) }
    var confirmingDelete by remember { mutableStateOf<List<WechatMediaLibrary.WxMediaEntry>?>(null) }
    // 可左右滑动的大图/视频查看：records 是当前分类的显示顺序，index 是点开的那张。
    var galleryRecords by remember { mutableStateOf<List<MediaRecord>?>(null) }
    var galleryIndex by remember { mutableIntStateOf(0) }

    // ---- 分类与分组 ----------------------------------------------------

    val chatsWithMedia = remember(data, media) {
        val lastAt = LinkedHashMap<String, Long>()
        for (entry in media) {
            if (entry.chatId.isBlank()) continue
            lastAt[entry.chatId] = maxOf(lastAt[entry.chatId] ?: 0L, entry.createdAtMillis)
        }
        lastAt.entries
            .sortedByDescending { it.value }
            .mapNotNull { (id, _) -> data.chat(id) }
    }
    val singleChats = remember(chatsWithMedia) {
        chatsWithMedia.filter { it.type == app.tellev.core.wechat.WX_CHAT_SINGLE }
    }
    val groupChats = remember(chatsWithMedia) {
        chatsWithMedia.filter { it.type == app.tellev.core.wechat.WX_CHAT_GROUP }
    }
    val activeSingle = singleChats.firstOrNull { it.id == selectedSingleId } ?: singleChats.firstOrNull()
    val activeGroup = groupChats.firstOrNull { it.id == selectedGroupId } ?: groupChats.firstOrNull()
    val mediaMoments = remember(media) { media.filter { it.source == WechatMediaLibrary.SRC_MOMENT } }
    val momentGroups = remember(mediaMoments, data) {
        mediaMoments.groupBy { it.postId }.entries
            .mapNotNull { (postId, entries) -> data.momentPost(postId)?.let { it to entries } }
            .sortedByDescending { (post, _) -> post.no }
    }
    val tabCounts = remember(media, storyEntries, avatars, singleChats, groupChats, mediaMoments) {
        mapOf(
            ML_TAB_ALL to media.size,
            ML_TAB_STORY to storyEntries.size,
            ML_TAB_AVATAR to avatars.size,
            ML_TAB_SINGLE to singleChats.sumOf { chat -> media.count { it.chatId == chat.id } },
            ML_TAB_GROUP to groupChats.sumOf { chat -> media.count { it.chatId == chat.id } },
            ML_TAB_MOMENTS to mediaMoments.size,
        )
    }
    val coroutineScope = rememberCoroutineScope()

    val currentEntries: List<WechatMediaLibrary.WxMediaEntry> = when (tab) {
        ML_TAB_ALL -> media
        ML_TAB_STORY -> storyEntries
        ML_TAB_AVATAR -> avatars
        ML_TAB_SINGLE -> activeSingle?.let { chat -> media.filter { it.chatId == chat.id } }.orEmpty()
        ML_TAB_GROUP -> activeGroup?.let { chat -> media.filter { it.chatId == chat.id } }.orEmpty()
        else -> mediaMoments
    }

    // 切到「正文」分类时重读一次当前会话的媒体记录，避免打开相册后才生成的新图没出现。
    LaunchedEffect(tab) {
        if (album == null && tab == ML_TAB_STORY) viewModel.refreshStoryMedia()
    }

    val listState = rememberLazyListState()
    val scrolled by remember {
        derivedStateOf {
            listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 220
        }
    }

    // 「点开的那张 → 当前显示列表」：滑动顺序和网格上看到的一致。
    fun openGallery(entries: List<WechatMediaLibrary.WxMediaEntry>, entry: WechatMediaLibrary.WxMediaEntry) {
        if (entries.isEmpty()) return
        galleryRecords = entries.map { it.toMediaRecord() }
        galleryIndex = entries.indexOfFirst { it.path == entry.path }.coerceAtLeast(0)
    }

    // 子层 back：预览/选择单/裁剪优先关闭，整页返回交给宿主。
    BackHandler(enabled = galleryRecords != null) { galleryRecords = null }
    BackHandler(enabled = cropJob != null) { cropJob = null }
    BackHandler(enabled = pickerPath != null) { pickerPath = null }
    BackHandler(enabled = actionPath != null) { actionPath = null }
    BackHandler(enabled = previewPath != null) { previewPath = null }
    BackHandler(enabled = selecting) {
        selecting = false
        selection = emptySet()
    }

    Box(Modifier.fillMaxSize().background(Wx.bg0)) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = if (selecting && selection.isNotEmpty()) 118.dp else 28.dp),
        ) {
            item(key = "ml-hero") {
                MediaLibraryHero(
                    latest = media.sortedByDescending { it.createdAtMillis }.take(6),
                    totalImages = media.count { !it.isVideo },
                    totalVideos = media.count { it.isVideo },
                    totalAvatars = avatars.size,
                )
            }
            item(key = "ml-tabs") {
                MediaLibraryTabs(
                    selected = tab,
                    counts = tabCounts,
                    onSelect = { next ->
                        tab = next
                        selecting = false
                        selection = emptySet()
                        // 切分类后回到内容开头（封面滚掉），不留在上一分类的滚动位置。
                        coroutineScope.launch { listState.animateScrollToItem(1) }
                    },
                )
            }
            when (tab) {
                ML_TAB_STORY -> {
                    if (storyFloors.isEmpty()) {
                        item(key = "ml-empty-story") {
                            MediaLibraryEmpty(stringResource(R.string.wx_media_library_empty))
                        }
                    } else {
                        storyFloors.forEach { floor ->
                            item(key = "ml-story-floor-${floor.messageId}") {
                                MediaSectionTitle(
                                    stringResource(R.string.mediagen_preview_floor, floor.index.toString()),
                                )
                            }
                            mediaGrid(
                                entries = floor.entries,
                                dataRoot = dataRoot,
                                selecting = selecting,
                                selection = selection,
                                keyPrefix = "ml-story-${floor.messageId}",
                                onOpen = { openGallery(storyEntries, it) },
                                onLong = { actionPath = it.path },
                                onToggle = { entry ->
                                    selection = if (entry.path in selection) selection - entry.path else selection + entry.path
                                },
                            )
                        }
                    }
                }

                ML_TAB_AVATAR -> {
                    val currentSessionId = sessionId.orEmpty()
                    val mine = avatars.filter { it.sessionId.isBlank() || it.sessionId == currentSessionId }
                    val others = avatars.filter {
                        it.sessionId.isNotBlank() && it.sessionId != currentSessionId
                    }
                    if (avatarScanning) {
                        item(key = "ml-avatar-scanning") { AvatarScanningRow() }
                    }
                    if (avatars.isEmpty() && !avatarScanning) {
                        item(key = "ml-empty-avatar") {
                            MediaLibraryEmpty(stringResource(R.string.wx_media_library_empty))
                        }
                    }
                    if (mine.isNotEmpty()) {
                        item(key = "ml-avatar-current") {
                            MediaSectionTitle(stringResource(R.string.wx_media_library_current_session))
                        }
                        avatarGrid(
                            entries = mine,
                            dataRoot = dataRoot,
                            selecting = selecting,
                            selection = selection,
                            keyPrefix = "ml-av-current",
                            onOpen = { previewPath = it.path },
                            onLong = {
                                selecting = true
                                selection = selection + it.path
                            },
                            onToggle = { entry ->
                                selection = if (entry.path in selection) selection - entry.path else selection + entry.path
                            },
                        )
                    }
                    others.groupBy { it.sessionId to it.sessionTitle }.forEach { (key, list) ->
                        item(key = "ml-avatar-session-${key.first}") {
                            MediaSectionTitle(
                                stringResource(
                                    R.string.wx_media_library_other_session,
                                    key.second.ifBlank { key.first },
                                ),
                            )
                        }
                        avatarGrid(
                            entries = list,
                            dataRoot = dataRoot,
                            selecting = selecting,
                            selection = selection,
                            keyPrefix = "ml-av-${key.first}",
                            onOpen = { previewPath = it.path },
                            onLong = {
                                selecting = true
                                selection = selection + it.path
                            },
                            onToggle = { entry ->
                                selection = if (entry.path in selection) selection - entry.path else selection + entry.path
                            },
                        )
                    }
                }

                ML_TAB_SINGLE -> {
                    if (singleChats.isEmpty()) {
                        item(key = "ml-empty-single") {
                            MediaLibraryEmpty(stringResource(R.string.wx_media_library_empty))
                        }
                    } else {
                        item(key = "ml-rail-single") {
                            ChatMediaRail(
                                data = data,
                                chats = singleChats,
                                activeId = activeSingle?.id,
                                onSelect = { selectedSingleId = it },
                            )
                        }
                        val chat = activeSingle
                        if (chat != null) {
                            val entries = media.filter { it.chatId == chat.id }
                            // 私聊时间轴：视频通话把普通聊天图片切成前后各段，所有段整体按
                            // 时间倒序排列（通话段用开始时间，普通段用段内最新一张的时间）；
                            // 没有媒体的通话段只参与切分、不显示。滑动查看按同一顺序拼接。
                            val segments = WechatMediaLibrary.privateChatSegments(
                                entries = entries,
                                calls = data.videoCalls.filter { it.contactId == chat.contactId },
                            )
                            val displayEntries = segments.flatMap { it.entries }
                            item(key = "ml-single-header-${chat.id}") {
                                MediaSectionTitle(
                                    buildString {
                                        append(data.chatDisplayName(chat))
                                        if (entries.isNotEmpty()) {
                                            append(" · ")
                                            append(countSummary(entries))
                                        }
                                    },
                                )
                            }
                            segments.forEachIndexed { index, segment ->
                                item(key = "ml-single-seg-${chat.id}-$index") {
                                    MediaSectionTitle(
                                        if (segment.callId != null) {
                                            stringResource(
                                                R.string.wx_media_library_call_group,
                                                mediaCompactTime(segment.startMillis),
                                            )
                                        } else {
                                            stringResource(R.string.wx_media_library_chat_media)
                                        },
                                    )
                                }
                                mediaGrid(
                                    entries = segment.entries,
                                    dataRoot = dataRoot,
                                    selecting = selecting,
                                    selection = selection,
                                    keyPrefix = "ml-single-${chat.id}-seg-$index",
                                    onOpen = { openGallery(displayEntries, it) },
                                    onLong = { actionPath = it.path },
                                    onToggle = { entry ->
                                        selection = if (entry.path in selection) selection - entry.path else selection + entry.path
                                    },
                                )
                            }
                        }
                    }
                }

                ML_TAB_GROUP -> {
                    if (groupChats.isEmpty()) {
                        item(key = "ml-empty-group") {
                            MediaLibraryEmpty(stringResource(R.string.wx_media_library_empty))
                        }
                    } else {
                        item(key = "ml-rail-group") {
                            ChatMediaRail(
                                data = data,
                                chats = groupChats,
                                activeId = activeGroup?.id,
                                onSelect = { selectedGroupId = it },
                            )
                        }
                        val chat = activeGroup
                        if (chat != null) {
                            val entries = media.filter { it.chatId == chat.id }
                                .sortedByDescending { it.createdAtMillis }
                            item(key = "ml-group-header-${chat.id}") {
                                MediaSectionTitle(
                                    buildString {
                                        append(data.chatDisplayName(chat))
                                        if (entries.isNotEmpty()) {
                                            append(" · ")
                                            append(countSummary(entries))
                                        }
                                    },
                                )
                            }
                            mediaGrid(
                                entries = entries,
                                dataRoot = dataRoot,
                                selecting = selecting,
                                selection = selection,
                                keyPrefix = "ml-group-${chat.id}",
                                onOpen = { openGallery(entries, it) },
                                onLong = { actionPath = it.path },
                                onToggle = { entry ->
                                    selection = if (entry.path in selection) selection - entry.path else selection + entry.path
                                },
                            )
                        }
                    }
                }

                ML_TAB_MOMENTS -> {
                    if (momentGroups.isEmpty()) {
                        item(key = "ml-empty-moments") {
                            MediaLibraryEmpty(stringResource(R.string.wx_media_library_empty))
                        }
                    } else {
                        val displayEntries = momentGroups.flatMap { it.second }
                        momentGroups.forEach { (post, entries) ->
                            item(key = "ml-moment-header-${post.id}") {
                                MomentMediaHeader(
                                    post = post,
                                    data = data,
                                    viewModel = viewModel,
                                )
                            }
                            mediaGrid(
                                entries = entries,
                                dataRoot = dataRoot,
                                selecting = selecting,
                                selection = selection,
                                keyPrefix = "ml-moment-${post.id}",
                                onOpen = { openGallery(displayEntries, it) },
                                onLong = { actionPath = it.path },
                                onToggle = { entry ->
                                    selection = if (entry.path in selection) selection - entry.path else selection + entry.path
                                },
                            )
                        }
                    }
                }

                else -> {
                    if (media.isEmpty()) {
                        item(key = "ml-empty-all") {
                            MediaLibraryEmpty(stringResource(R.string.wx_media_library_empty))
                        }
                    } else {
                        val ordered = media.sortedByDescending { it.createdAtMillis }
                        val dated = ordered.groupBy { mediaDateLabel(it.createdAtMillis) }
                        for ((label, entries) in dated) {
                            if (label.isNotBlank()) {
                                item(key = "ml-date-$label") { MediaSectionTitle(label) }
                            }
                            mediaGrid(
                                entries = entries,
                                dataRoot = dataRoot,
                                selecting = selecting,
                                selection = selection,
                                keyPrefix = "ml-all-$label",
                                onOpen = { openGallery(ordered, it) },
                                onLong = { actionPath = it.path },
                                onToggle = { entry ->
                                    selection = if (entry.path in selection) selection - entry.path else selection + entry.path
                                },
                            )
                        }
                    }
                }
            }
            item(key = "ml-bottom-space") { Spacer(Modifier.height(8.dp)) }
        }

        // 浮层顶栏：透明盖在封面上，滚过封面后转实底；多选时显示已选数量。
        WxTopBar(
            title = when {
                selecting -> stringResource(R.string.wx_media_library_selected, selection.size)
                scrolled -> stringResource(R.string.wx_media_library_title)
                else -> ""
            },
            onBack = {
                if (selecting) {
                    selecting = false
                    selection = emptySet()
                } else {
                    onBack()
                }
            },
            overlay = !scrolled && !selecting,
            actions = {
                if (selecting) {
                    val allSelected = currentEntries.isNotEmpty() && selection.size >= currentEntries.size
                    TextButton(onClick = {
                        selection = if (allSelected) emptySet() else currentEntries.map { it.path }.toSet()
                    }) {
                        Text(
                            stringResource(
                                if (allSelected) R.string.wx_media_library_deselect_all
                                else R.string.wx_media_library_select_all,
                            ),
                            color = if (scrolled || selecting) Wx.brand else Color.White,
                            fontSize = 15.sp,
                        )
                    }
                } else {
                    TextButton(onClick = { selecting = true }) {
                        Text(
                            stringResource(R.string.wx_media_library_select),
                            color = if (scrolled) Wx.fg0 else Color.White,
                            fontSize = 15.sp,
                        )
                    }
                }
            },
            modifier = if (scrolled || selecting) Modifier.background(Wx.bg0.copy(alpha = 0.94f)) else Modifier,
        )

        // 滚过封面后的吸顶分类：行内那条随封面滚走，这里在顶栏下方浮一条同款。
        // （stickyHeader 会贴到状态栏里，胶囊会被系统栏遮住，所以用固定浮层。）
        AnimatedVisibility(
            visible = scrolled && !selecting,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            Box(Modifier.fillMaxWidth().statusBarsPadding().padding(top = WxDim.TOP_BAR.dp)) {
                MediaLibraryTabs(
                    selected = tab,
                    counts = tabCounts,
                    onSelect = { next ->
                        tab = next
                        selection = emptySet()
                        coroutineScope.launch { listState.animateScrollToItem(1) }
                    },
                )
            }
        }

        // 底部悬浮玻璃删除条。
        AnimatedVisibility(
            visible = selecting && selection.isNotEmpty(),
            enter = slideInVertically { it } + fadeIn(),
            exit = slideOutVertically { it } + fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            val shape = RoundedCornerShape(20.dp)
            Row(
                modifier = Modifier
                    .navigationBarsPadding()
                    .padding(horizontal = 24.dp, vertical = 20.dp)
                    .fillMaxWidth()
                    .shadow(12.dp, shape)
                    .clip(shape)
                    .background(Wx.bg2.copy(alpha = 0.88f))
                    .border(1.dp, Color.White.copy(alpha = 0.10f), shape)
                    .clickable {
                        confirmingDelete = selection.mapNotNull { entriesByPath[it] }
                    }
                    .padding(vertical = 14.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                WxIcon(WxIcDelete, contentDescription = null, tint = Wx.red, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    stringResource(R.string.wx_media_library_delete_count, selection.size),
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Wx.red,
                )
            }
        }
    }

    // ---- 子层 ------------------------------------------------------------

    // 大图/视频查看器：可按当前分类的显示顺序左右滑动。
    galleryRecords?.let { records ->
        app.tellev.feature.chat.MediaPagerLightbox(
            records = records,
            initialIndex = galleryIndex,
            dataRoot = dataRoot,
            defaultSound = false,
            onDismiss = { galleryRecords = null },
        )
    }

    // 头像大头预览 + 设为头像/删除。
    previewPath?.let { path ->
        entriesByPath[path]?.let { entry ->
            AvatarPreviewOverlay(
                entry = entry,
                dataRoot = dataRoot,
                onDismiss = { previewPath = null },
                onSetContact = {
                    pickerPath = path
                },
                onSetMe = {
                    assignAsMeAvatar(viewModel, data, entry, dataRoot, context) { uri ->
                        cropJob = AvatarCropJob(uri, null, originalSource = entry.path)
                    }
                    previewPath = null
                },
                onDelete = {
                    confirmingDelete = listOf(entry)
                    previewPath = null
                },
            )
        } ?: run { previewPath = null }
    }

    // 非头像图片的长按操作单：查看 / 设为头像 / 多选 / 删除。
    actionPath?.let { path ->
        entriesByPath[path]?.let { entry ->
            EntryActionSheet(
                entry = entry,
                onDismiss = { actionPath = null },
                onPreview = {
                    actionPath = null
                    openGallery(currentEntries, entry)
                },
                onSetContact = {
                    actionPath = null
                    pickerPath = path
                },
                onSetMe = {
                    actionPath = null
                    assignAsMeAvatar(viewModel, data, entry, dataRoot, context) { uri ->
                        cropJob = AvatarCropJob(uri, null, originalSource = entry.path)
                    }
                },
                onCopyPrompt = {
                    actionPath = null
                    clipboard.setText(AnnotatedString(entry.prompt))
                    Toast.makeText(
                        context,
                        context.getString(R.string.mediagen_copied_raw),
                        Toast.LENGTH_SHORT,
                    ).show()
                },
                onSelectMode = {
                    actionPath = null
                    selecting = true
                    selection = setOf(entry.path)
                },
                onDelete = {
                    actionPath = null
                    confirmingDelete = listOf(entry)
                },
            )
        } ?: run { actionPath = null }
    }

    // 联系人选择：把库里的图设为谁的avatar。
    pickerPath?.let { path ->
        entriesByPath[path]?.let { entry ->
            ContactPickerOverlay(
                data = data,
                entry = entry,
                onDismiss = { pickerPath = null },
                onPick = { contactId ->
                    pickerPath = null
                    previewPath = null
                    assignAsContactAvatar(
                        viewModel = viewModel,
                        data = data,
                        entry = entry,
                        contactId = contactId,
                        dataRoot = dataRoot,
                        context = context,
                        onNeedsCrop = { uri ->
                            cropJob = AvatarCropJob(uri, contactId, originalSource = entry.path)
                        },
                    )
                },
            )
        } ?: run { pickerPath = null }
    }

    // 头像裁剪：任意图片（原图/聊天图/朋友圈图）先裁成 256×256 再落成联系人/我的头像。
    cropJob?.let { job ->
        AvatarCropDialog(
            uri = job.uri,
            context = context,
            onDismiss = { cropJob = null },
            onCropped = { bytes ->
                cropJob = null
                val saved = { ok: Boolean ->
                    if (ok) {
                        Toast.makeText(
                            context,
                            UiStrings.get(S.wx_media_library_avatar_saved),
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                }
                if (job.contactId == null) {
                    viewModel.saveMeAvatar(bytes, saved)
                } else {
                    viewModel.saveContactAvatarFromLibrary(
                        job.contactId,
                        bytes,
                        originalSource = job.originalSource,
                        onDone = saved,
                    )
                }
            },
        )
    }

    // 删除确认：头像和媒体分开措辞（头像删的是绑定关系来源）。
    confirmingDelete?.let { entries ->
        if (entries.isNotEmpty()) {
            val allAvatars = entries.all { it.isAvatar }
            WxDialog(
                onDismiss = { confirmingDelete = null },
                text = stringResource(
                    if (allAvatars) R.string.wx_media_library_delete_avatar_confirm
                    else R.string.wx_media_library_delete_confirm,
                ),
                confirmText = stringResource(R.string.wx_delete),
                destructive = true,
                onConfirm = {
                    confirmingDelete = null
                    selecting = false
                    selection = emptySet()
                    if (deleteMedia != null) deleteMedia(entries) else viewModel.deleteMediaEntries(entries)
                },
                dismissText = stringResource(R.string.wx_cancel),
            )
        } else {
            confirmingDelete = null
        }
    }
}

/**
 * 待裁剪的头像：[contactId] 为空 = 设为「我」；[originalSource] 是这张图在数据根下的
 * 原始路径（裁好后复制存档成 avai-*，以后可反复在原图上重裁）。
 */
private data class AvatarCropJob(
    val uri: android.net.Uri,
    val contactId: String?,
    val originalSource: String = "",
)

// ----------------------------------------------------------------------
// 封面 + 分类胶囊
// ----------------------------------------------------------------------

/**
 * 磨砂封面：最新 6 张图 3×2 平铺、24dp 高斯模糊，上面压两层渐变（上黑下 bg0）让白字
 * 与页面底色自然接上。没有媒体时退成品牌色渐变。
 */
@Composable
private fun MediaLibraryHero(
    latest: List<WechatMediaLibrary.WxMediaEntry>,
    totalImages: Int,
    totalVideos: Int,
    totalAvatars: Int,
) {
    val graph = LocalTellevGraph.current
    val dataRoot = remember(graph) { graph.dataStore.layout.root.toFile() }
    val density = LocalDensity.current
    val statusBarDp = with(density) { WindowInsets.statusBars.getBottom(density).toDp() }
    Box(
        Modifier
            .fillMaxWidth()
            .height(214.dp + statusBarDp)
            .clip(RoundedCornerShape(bottomStart = 24.dp, bottomEnd = 24.dp)),
    ) {
        if (latest.isEmpty()) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Brush.verticalGradient(listOf(Wx.coverTop, Wx.coverBottom))),
            )
        } else {
            Row(
                Modifier
                    .fillMaxSize()
                    .blur(26.dp, edgeTreatment = BlurredEdgeTreatment.Unbounded),
            ) {
                for (column in 0..2) {
                    Column(Modifier.weight(1f).fillMaxSize()) {
                        for (rowIndex in 0..1) {
                            val entry = latest[(column * 2 + rowIndex) % latest.size]
                            // 视频用首帧封面，直接加载 mp4 解不出画面。
                            val file = remember(entry.path, entry.posterPath) {
                                displayFileFor(entry, dataRoot)
                            }
                            if (file != null) {
                                SubcomposeAsyncImage(
                                    model = file,
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxWidth().weight(1f),
                                )
                            } else {
                                Box(Modifier.fillMaxWidth().weight(1f).background(Wx.videoPosterBg))
                            }
                        }
                    }
                }
            }
        }
        // 上沿压暗保证返回/选择图标可读，下沿渐入页面底色。
        Box(
            Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        colorStops = arrayOf(
                            0f to Color.Black.copy(alpha = 0.28f),
                            0.35f to Color.Transparent,
                            0.62f to Wx.bg0.copy(alpha = 0.32f),
                            1f to Wx.bg0,
                        ),
                    ),
                ),
        )
        Box(
            Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        listOf(Wx.brand.copy(alpha = 0.14f), Color.Transparent),
                    ),
                ),
        )
        Column(
            Modifier
                .align(Alignment.BottomStart)
                .statusBarsPadding()
                .padding(start = 20.dp, end = 20.dp, bottom = 18.dp),
        ) {
            Text(
                stringResource(R.string.wx_media_library_title),
                fontSize = 28.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                stringResource(
                    R.string.wx_media_library_stats,
                    totalImages,
                    totalVideos,
                    totalAvatars,
                ),
                fontSize = 13.sp,
                color = Color.White.copy(alpha = 0.78f),
            )
        }
    }
}

/** 吸顶分类胶囊：选中为品牌实底，未选中为半透明白板（暗色深板）。 */
@Composable
private fun MediaLibraryTabs(
    selected: String,
    counts: Map<String, Int>,
    onSelect: (String) -> Unit,
) {
    val tabs = listOf(
        ML_TAB_ALL to R.string.wx_media_library_tab_all,
        ML_TAB_STORY to R.string.wx_media_library_tab_story,
        ML_TAB_AVATAR to R.string.wx_media_library_tab_avatars,
        ML_TAB_SINGLE to R.string.wx_media_library_tab_private,
        ML_TAB_GROUP to R.string.wx_media_library_tab_groups,
        ML_TAB_MOMENTS to R.string.wx_media_library_tab_moments,
    )
    Box(Modifier.fillMaxWidth().background(Wx.bg0.copy(alpha = 0.95f))) {
        Row(
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            tabs.forEach { (key, label) ->
                val active = key == selected
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .clip(RoundedCornerShape(18.dp))
                        .background(if (active) Wx.brand else Wx.bg2.copy(alpha = 0.72f))
                        .border(
                            1.dp,
                            if (active) Wx.brand.copy(alpha = 0.45f) else Wx.line,
                            RoundedCornerShape(18.dp),
                        )
                        .clickable { onSelect(key) }
                        .padding(horizontal = 14.dp, vertical = 7.dp),
                ) {
                    Text(
                        stringResource(label),
                        fontSize = 14.sp,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (active) Color.White else Wx.fg0,
                    )
                    val count = counts[key] ?: 0
                    if (count > 0) {
                        Spacer(Modifier.width(5.dp))
                        Text(
                            count.toString(),
                            fontSize = 10.sp,
                            color = if (active) Color.White.copy(alpha = 0.8f) else Wx.fg2,
                        )
                    }
                }
            }
        }
        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(1.dp).background(Wx.line))
    }
}

// ----------------------------------------------------------------------
// 网格
// ----------------------------------------------------------------------

private fun LazyListScope.mediaGrid(
    entries: List<WechatMediaLibrary.WxMediaEntry>,
    dataRoot: File,
    selecting: Boolean,
    selection: Set<String>,
    keyPrefix: String,
    onOpen: (WechatMediaLibrary.WxMediaEntry) -> Unit,
    onLong: (WechatMediaLibrary.WxMediaEntry) -> Unit,
    onToggle: (WechatMediaLibrary.WxMediaEntry) -> Unit,
) {
    entries.chunked(3).forEachIndexed { rowIndex, row ->
        item(key = "$keyPrefix-row-$rowIndex") {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 1.5.dp),
                horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                row.forEach { entry ->
                    MediaGridCell(
                        entry = entry,
                        dataRoot = dataRoot,
                        modifier = Modifier.weight(1f),
                        selecting = selecting,
                        selected = entry.path in selection,
                        onClick = {
                            if (selecting) onToggle(entry) else onOpen(entry)
                        },
                        onLongClick = {
                            if (selecting) onToggle(entry) else onLong(entry)
                        },
                    )
                }
                repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

private fun LazyListScope.avatarGrid(
    entries: List<WechatMediaLibrary.WxMediaEntry>,
    dataRoot: File,
    selecting: Boolean,
    selection: Set<String>,
    keyPrefix: String,
    onOpen: (WechatMediaLibrary.WxMediaEntry) -> Unit,
    onLong: (WechatMediaLibrary.WxMediaEntry) -> Unit,
    onToggle: (WechatMediaLibrary.WxMediaEntry) -> Unit,
) {
    entries.chunked(4).forEachIndexed { rowIndex, row ->
        item(key = "$keyPrefix-row-$rowIndex") {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                row.forEach { entry ->
                    AvatarGridCell(
                        entry = entry,
                        dataRoot = dataRoot,
                        modifier = Modifier.weight(1f),
                        selecting = selecting,
                        selected = entry.path in selection,
                        onClick = {
                            if (selecting) onToggle(entry) else onOpen(entry)
                        },
                        onLongClick = {
                            if (selecting) onToggle(entry) else onLong(entry)
                        },
                    )
                }
                repeat(4 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

/** 普通媒体格：1:1、10dp 圆角，图下方一行创建时间；视频盖播放圆钮，通话帧左上角电话角标。 */
@Composable
private fun MediaGridCell(
    entry: WechatMediaLibrary.WxMediaEntry,
    dataRoot: File,
    modifier: Modifier = Modifier,
    selecting: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.96f else 1f, label = "media-cell-scale")
    val shape = RoundedCornerShape(10.dp)
    val file = remember(entry.path, entry.posterPath) { displayFileFor(entry, dataRoot) }
    Column(
        modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .combinedClickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick,
                onLongClick = onLongClick,
            ),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(shape)
                .background(if (file != null) Wx.bg1 else Wx.videoPosterBg),
        ) {
            if (file != null) {
                SubcomposeAsyncImage(
                    model = file,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            // 底部一层轻微暗角，角标/播放钮在任何图上都读得清。
            Box(
                Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            colorStops = arrayOf(
                                0f to Color.Transparent,
                                0.72f to Color.Transparent,
                                1f to Color.Black.copy(alpha = 0.28f),
                            ),
                        ),
                    ),
            )
            if (selected) {
                Box(Modifier.fillMaxSize().background(Wx.brand.copy(alpha = 0.18f)))
            }
            if (entry.isVideo) {
                Box(
                    Modifier
                        .align(Alignment.Center)
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.34f))
                        .border(1.dp, Color.White.copy(alpha = 0.35f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("▶", color = Color.White, fontSize = 15.sp)
                }
            }
            when (entry.source) {
                WechatMediaLibrary.SRC_CALL -> CellBadge(
                    modifier = Modifier.align(Alignment.TopStart).padding(5.dp),
                    icon = WxIcCall,
                    tint = Color.White,
                )
                WechatMediaLibrary.SRC_MOMENT -> CellBadge(
                    modifier = Modifier.align(Alignment.BottomStart).padding(5.dp),
                    icon = WxIcMoments,
                    tint = Color.White.copy(alpha = 0.92f),
                )
            }
            if (selecting) {
                SelectionMark(
                    selected = selected,
                    modifier = Modifier.align(Alignment.TopEnd).padding(5.dp),
                )
            }
        }
        if (entry.createdAtMillis != 0L) {
            Text(
                mediaCompactTime(entry.createdAtMillis),
                fontSize = 10.sp,
                color = Wx.fg2,
                maxLines = 1,
                modifier = Modifier.padding(top = 3.dp),
            )
        }
    }
}

/** 头像格：76dp 级圆角方图 + 名字；在用绿点、原图/我 角标。 */
@Composable
private fun AvatarGridCell(
    entry: WechatMediaLibrary.WxMediaEntry,
    dataRoot: File,
    modifier: Modifier = Modifier,
    selecting: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.95f else 1f, label = "avatar-cell-scale")
    val shape = RoundedCornerShape(14.dp)
    val file = remember(dataRoot, entry.path) { WechatMediaFiles.resolve(dataRoot, entry.path) } ?: return
    Column(
        modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(shape)
            .combinedClickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick,
                onLongClick = onLongClick,
            )
            .padding(4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(RoundedCornerShape(12.dp))
                .background(Wx.bg1),
        ) {
            SubcomposeAsyncImage(
                model = file,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            if (entry.inUse) {
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .padding(5.dp)
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(Wx.green)
                        .border(1.5.dp, Wx.bg2, CircleShape),
                )
            }
            val badge = when {
                entry.source == WechatMediaLibrary.SRC_AVATAR_ORIGINAL ->
                    stringResource(R.string.wx_media_library_avatar_original) to Wx.purple
                entry.ownerIsMe ->
                    stringResource(R.string.wx_media_library_me) to Wx.brand
                else -> null
            }
            if (badge != null) {
                Text(
                    badge.first,
                    fontSize = 9.sp,
                    lineHeight = 13.sp,
                    color = Color.White,
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(4.dp)
                        .background(badge.second.copy(alpha = 0.86f), RoundedCornerShape(4.dp))
                        .padding(horizontal = 4.dp, vertical = 1.dp),
                )
            }
            if (selecting) {
                SelectionMark(
                    selected = selected,
                    modifier = Modifier.align(Alignment.TopStart).padding(5.dp),
                )
            }
            if (selected) {
                Box(Modifier.fillMaxSize().background(Wx.brand.copy(alpha = 0.18f)))
            }
        }
        Spacer(Modifier.height(5.dp))
        Text(
            if (entry.ownerIsMe) {
                stringResource(R.string.wx_media_library_me)
            } else {
                entry.ownerName.ifBlank { "?" }
            },
            fontSize = 11.sp,
            color = if (entry.inUse) Wx.fg0 else Wx.fg1,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** 格子角上的小图标胶囊（通话/朋友圈来源）。 */
@Composable
private fun CellBadge(
    modifier: Modifier = Modifier,
    icon: WxIconData,
    tint: Color,
) {
    Box(
        modifier
            .size(20.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(Color.Black.copy(alpha = 0.36f)),
        contentAlignment = Alignment.Center,
    ) {
        WxIcon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(12.dp))
    }
}

/** 多选勾选圈：未选=白描边半透底；已选=品牌实底白勾。 */
@Composable
private fun SelectionMark(selected: Boolean, modifier: Modifier = Modifier) {
    Box(
        modifier
            .size(21.dp)
            .clip(CircleShape)
            .background(if (selected) Wx.brand else Color.Black.copy(alpha = 0.26f))
            .border(1.5.dp, if (selected) Wx.brand else Color.White.copy(alpha = 0.85f), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        if (selected) {
            Text("✓", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        }
    }
}

// ----------------------------------------------------------------------
// 导轨 / 小标题 / 空态 / 扫描行
// ----------------------------------------------------------------------

/** 私聊/群聊横向导轨：头像 + 名字，选中项品牌描边。 */
@Composable
private fun ChatMediaRail(
    data: WechatData,
    chats: List<WxChat>,
    activeId: String?,
    onSelect: (String) -> Unit,
) {
    LazyRow(
        Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        items(chats, key = { it.id }) { chat ->
            val active = chat.id == activeId
            val shape = RoundedCornerShape(14.dp)
            Column(
                Modifier
                    .width(68.dp)
                    .clip(shape)
                    .background(if (active) Wx.brand.copy(alpha = 0.10f) else Color.Transparent)
                    .clickable { onSelect(chat.id) }
                    .padding(vertical = 6.dp, horizontal = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    Modifier
                        .size(52.dp)
                        .then(
                            if (active) {
                                Modifier.border(2.dp, Wx.brand, RoundedCornerShape(12.dp))
                            } else {
                                Modifier
                            },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    WxAvatarBox(data = data, chat = chat, size = 44.dp)
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    data.chatDisplayName(chat).ifBlank { stringResource(R.string.wx_chat_unnamed) },
                    fontSize = 11.sp,
                    color = if (active) Wx.brand else Wx.fg1,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun MediaSectionTitle(text: String) {
    Text(
        text,
        fontSize = 12.sp,
        lineHeight = 17.sp,
        fontWeight = FontWeight.Medium,
        color = Wx.fg1,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 6.dp),
    )
}

@Composable
private fun MediaLibraryEmpty(text: String) {
    Column(
        Modifier.fillMaxWidth().padding(vertical = 72.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        WxIcon(WxIcFolder, contentDescription = null, tint = Wx.fg2, modifier = Modifier.size(52.dp))
        Spacer(Modifier.height(14.dp))
        Text(text, fontSize = 14.sp, color = Wx.fg1)
    }
}

@Composable
private fun AvatarScanningRow() {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CircularProgressIndicator(
            modifier = Modifier.size(14.dp),
            strokeWidth = 2.dp,
            color = Wx.brand,
        )
        Spacer(Modifier.width(8.dp))
        Text(
            stringResource(R.string.wx_media_library_scanning),
            fontSize = 12.sp,
            color = Wx.fg1,
        )
    }
}

/** 朋友圈分组头：作者头像 + 名字 + 时间 + 一句话正文。 */
@Composable
private fun MomentMediaHeader(
    post: WxMomentPost,
    data: WechatData,
    viewModel: WechatViewModel,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MomentAvatar(
            viewModel = viewModel,
            data = data,
            authorId = post.contactId,
            size = 30.dp,
        )
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Text(
                data.momentAuthorName(post.contactId),
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = Wx.link,
                maxLines = 1,
            )
            if (post.text.isNotBlank()) {
                Text(
                    post.text,
                    fontSize = 12.sp,
                    color = Wx.fg1,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Text(
            mediaDateLabel(post.createdAtMillis),
            fontSize = 11.sp,
            color = Wx.fg2,
        )
    }
}

// ----------------------------------------------------------------------
// 头像预览 / 图片操作单 / 联系人选择
// ----------------------------------------------------------------------

/** 头像大头预览：大图 + 主人 + 来源 + 三个操作。 */
@Composable
private fun AvatarPreviewOverlay(
    entry: WechatMediaLibrary.WxMediaEntry,
    dataRoot: File,
    onDismiss: () -> Unit,
    onSetContact: () -> Unit,
    onSetMe: () -> Unit,
    onDelete: () -> Unit,
) {
    val file = remember(dataRoot, entry.path) { WechatMediaFiles.resolve(dataRoot, entry.path) } ?: return
    val shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp)
    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.32f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss,
                ),
        )
        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .clip(shape)
                .background(Wx.bg2.copy(alpha = 0.97f))
                // 吃掉面板内的空白点击，避免落到底下的遮罩把手层关掉。
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) {}
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 18.dp),
        ) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = 250.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(Wx.bg1),
                contentAlignment = Alignment.Center,
            ) {
                SubcomposeAsyncImage(
                    model = file,
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxWidth().height(250.dp),
                )
            }
            Spacer(Modifier.height(14.dp))
            Text(
                if (entry.ownerIsMe) {
                    stringResource(R.string.wx_media_library_me)
                } else {
                    entry.ownerName.ifBlank { "?" }
                },
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                color = Wx.fg0,
            )
            Spacer(Modifier.height(2.dp))
            val sourceLabel = when {
                entry.ownerIsMe -> stringResource(R.string.wx_media_library_me)
                entry.source == WechatMediaLibrary.SRC_AVATAR_ORIGINAL ->
                    stringResource(R.string.wx_media_library_avatar_original)
                entry.inUse -> stringResource(R.string.wx_media_library_in_use)
                else -> entry.ownerName
            }
            val sessionLabel = entry.sessionTitle.ifBlank { stringResource(R.string.wx_media_library_current_session) }
            Text(
                "$sessionLabel · $sourceLabel",
                fontSize = 12.sp,
                color = Wx.fg1,
            )
            if (entry.prompt.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    entry.prompt,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    color = Wx.fg1,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                WxPrimaryButton(
                    stringResource(R.string.wx_media_library_set_contact_avatar),
                    Modifier.weight(1f),
                    tonal = true,
                ) { onSetContact() }
                WxPrimaryButton(
                    stringResource(R.string.wx_media_library_set_me_avatar),
                    Modifier.weight(1f),
                    tonal = true,
                ) { onSetMe() }
            }
            Spacer(Modifier.height(10.dp))
            WxPrimaryButton(
                stringResource(R.string.wx_delete),
                Modifier.fillMaxWidth(),
                destructive = true,
                tonal = true,
            ) { onDelete() }
        }
    }
}

/** 任意图片的长按操作单：查看 / 设为头像 / 多选 / 删除。 */
@Composable
private fun EntryActionSheet(
    entry: WechatMediaLibrary.WxMediaEntry,
    onDismiss: () -> Unit,
    onPreview: () -> Unit,
    onSetContact: () -> Unit,
    onSetMe: () -> Unit,
    onCopyPrompt: () -> Unit,
    onSelectMode: () -> Unit,
    onDelete: () -> Unit,
) {
    // 条目与动作成对构建：图片多出两个「设为头像」，视频没有；有原提示词的才给复制。
    val actions = buildList {
        add(stringResource(R.string.wx_media_library_view) to onPreview)
        if (entry.prompt.isNotBlank()) {
            add(stringResource(R.string.mediagen_copy_prompt) to onCopyPrompt)
        }
        if (!entry.isVideo) {
            add(stringResource(R.string.wx_media_library_set_contact_avatar) to onSetContact)
            add(stringResource(R.string.wx_media_library_set_me_avatar) to onSetMe)
        }
        add(stringResource(R.string.wx_media_library_select) to onSelectMode)
        add(stringResource(R.string.wx_delete) to onDelete)
    }
    WxActionSheet(
        onDismiss = onDismiss,
        items = actions.map { (label, _) -> WxActionSheetItem(label) },
        cancelText = stringResource(R.string.wx_cancel),
        onSelectItem = { index -> actions.getOrNull(index)?.second?.invoke() },
    )
}

/** 联系人选择层：头像 + 名字 + 在用标记。 */
@Composable
private fun ContactPickerOverlay(
    data: WechatData,
    entry: WechatMediaLibrary.WxMediaEntry,
    onDismiss: () -> Unit,
    onPick: (String) -> Unit,
) {
    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.32f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss,
                ),
        )
        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .clip(RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp))
                .background(Wx.bg2)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) {}
                .navigationBarsPadding()
                .padding(vertical = 16.dp),
        ) {
            Text(
                stringResource(R.string.wx_media_library_pick_contact),
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                color = Wx.fg0,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 10.dp),
            )
            if (data.contacts.isEmpty()) {
                Text(
                    stringResource(R.string.wx_media_library_pick_contact_empty),
                    fontSize = 13.sp,
                    color = Wx.fg1,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 24.dp),
                )
            } else {
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 380.dp)) {
                    items(data.contacts, key = { it.id }) { contact ->
                        val same = contact.avatarPath == entry.path
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable { onPick(contact.id) }
                                .padding(horizontal = 20.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            WxContactAvatar(data = data, contactId = contact.id, size = 40.dp)
                            Spacer(Modifier.width(12.dp))
                            Text(
                                contact.displayName(),
                                fontSize = 16.sp,
                                color = Wx.fg0,
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (same) {
                                Text(
                                    stringResource(R.string.wx_media_library_in_use),
                                    fontSize = 12.sp,
                                    color = Wx.brand,
                                )
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            Box(
                Modifier
                    .padding(horizontal = 16.dp)
                    .fillMaxWidth(),
            ) {
                WxPrimaryButton(
                    stringResource(R.string.wx_cancel),
                    Modifier.fillMaxWidth(),
                    tonal = true,
                ) { onDismiss() }
            }
        }
    }
}

// ----------------------------------------------------------------------
// 设为头像流程
// ----------------------------------------------------------------------

/** 已裁好的头像文件（以 av- 开头，AI 原图 avai- 与我的 av-me- 除外）。 */
private fun isCroppedAvatarFile(path: String): Boolean {
    if (!path.startsWith("user/avatars/")) return false
    val name = path.substringAfterLast('/')
    return name.startsWith("av-") && !name.startsWith("av-me-") && !name.startsWith("avai-")
}

/** 设为联系人头像：已裁好的直接复制，其余图先弹裁剪框。 */
private fun assignAsContactAvatar(
    viewModel: WechatViewModel,
    data: WechatData,
    entry: WechatMediaLibrary.WxMediaEntry,
    contactId: String,
    dataRoot: File,
    context: android.content.Context,
    onNeedsCrop: (android.net.Uri) -> Unit,
) {
    if (data.contact(contactId)?.avatarPath == entry.path) {
        Toast.makeText(context, UiStrings.get(S.wx_media_library_avatar_saved), Toast.LENGTH_SHORT).show()
        return
    }
    if (isCroppedAvatarFile(entry.path)) {
        // 原图一并复制：换了这张头像之后，仍能在联系人编辑里回到原图重裁。
        viewModel.copyAvatarToContact(
            path = entry.path,
            contactId = contactId,
            originalPath = entry.originalPath,
        ) { ok ->
            if (ok) Toast.makeText(context, UiStrings.get(S.wx_media_library_avatar_saved), Toast.LENGTH_SHORT).show()
        }
    } else {
        val file = WechatMediaFiles.resolve(dataRoot, entry.path) ?: return
        if (file.isFile) onNeedsCrop(android.net.Uri.fromFile(file))
    }
}

/** 设为我的头像：当前就是它则跳过；已裁好的复制，其余先裁剪。 */
private fun assignAsMeAvatar(
    viewModel: WechatViewModel,
    data: WechatData,
    entry: WechatMediaLibrary.WxMediaEntry,
    dataRoot: File,
    context: android.content.Context,
    onNeedsCrop: (android.net.Uri) -> Unit,
) {
    if (data.userInfo.avatarPath == entry.path) {
        Toast.makeText(context, UiStrings.get(S.wx_media_library_avatar_saved), Toast.LENGTH_SHORT).show()
        return
    }
    if (isCroppedAvatarFile(entry.path) || entry.path.startsWith("user/avatars/av-me-")) {
        viewModel.copyAvatarToMe(entry.path) { ok ->
            if (ok) Toast.makeText(context, UiStrings.get(S.wx_media_library_avatar_saved), Toast.LENGTH_SHORT).show()
        }
    } else {
        val file = WechatMediaFiles.resolve(dataRoot, entry.path) ?: return
        if (file.isFile) onNeedsCrop(android.net.Uri.fromFile(file))
    }
}

// ----------------------------------------------------------------------
// 小工具
// ----------------------------------------------------------------------

/** 网格/封面显示用文件：视频取首帧封面，图片取原文件；文件不在返回 null。 */
private fun displayFileFor(
    entry: WechatMediaLibrary.WxMediaEntry,
    dataRoot: File,
): File? {
    val path = if (entry.isVideo && entry.posterPath.isNotBlank()) entry.posterPath else entry.path
    return WechatMediaFiles.resolve(dataRoot, path)?.takeIf { it.isFile }
}

private fun countSummary(entries: List<WechatMediaLibrary.WxMediaEntry>): String {
    val images = entries.count { !it.isVideo }
    val videos = entries.count { it.isVideo }
    return UiStrings.get(S.wx_media_library_count_summary, images, videos)
}

/** 图/视频下角的创建时间：同年只给「月-日 时:分」，跨年带年份。 */
private fun mediaCompactTime(millis: Long): String {
    if (millis == 0L) return ""
    val then = Calendar.getInstance().apply { timeInMillis = millis }
    val sameYear = Calendar.getInstance().get(Calendar.YEAR) == then.get(Calendar.YEAR)
    val pattern = if (sameYear) "MM-dd HH:mm" else "u-MM-dd HH:mm"
    return app.tellev.core.wechat.WechatTimeFormat.fmt(millis, pattern)
}

private fun mediaDateLabel(millis: Long): String {
    if (millis == 0L) return ""
    val today = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }
    val thatDay = Calendar.getInstance().apply {
        timeInMillis = millis
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }
    val diffDays = ((today.timeInMillis - thatDay.timeInMillis) / 86_400_000L).toInt()
    return when (diffDays) {
        0 -> UiStrings.get(S.wx_media_library_today)
        1 -> UiStrings.get(S.wx_media_library_yesterday)
        else -> java.text.DateFormat.getDateInstance(
            java.text.DateFormat.MEDIUM,
            Locale.getDefault(),
        ).format(java.util.Date(millis))
    }
}

/** 头像/媒体条目 → 共用大图查看器的记录。 */
private fun WechatMediaLibrary.WxMediaEntry.toMediaRecord(): MediaRecord = MediaRecord(
    id = path,
    sessionId = sessionId,
    messageId = messageId.ifBlank { path },
    occurrence = 0,
    promptHash = "",
    rawPrompt = prompt,
    status = MediaGenStatus.DONE,
    relativePath = path,
    mediaType = if (isVideo) MEDIA_TYPE_VIDEO else MEDIA_TYPE_IMAGE,
    format = path.substringAfterLast('.', "png"),
    posterPath = posterPath.takeIf { it.isNotBlank() },
    createdAtMillis = createdAtMillis,
)