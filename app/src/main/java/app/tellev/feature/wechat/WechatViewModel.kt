package app.tellev.feature.wechat

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import app.tellev.core.plugin.PluginPermission
import app.tellev.core.security.SecretStore
import app.tellev.core.storage.StDataStore
import app.tellev.core.model.ChatMessage
import app.tellev.core.model.MessageRole
import app.tellev.core.wechat.WechatComms
import app.tellev.core.wechat.WechatContactMerge
import app.tellev.core.wechat.WechatMomentsOps
import app.tellev.core.wechat.WechatSessionSettings
import app.tellev.core.wechat.WechatStoryBridge
import app.tellev.core.wechat.WX_CUSTOM_API_KEY_SECRET_ID
import app.tellev.core.wechat.WX_MSG_IMAGE
import app.tellev.core.wechat.WX_MSG_LOCATION
import app.tellev.core.wechat.WX_MSG_QUOTE
import app.tellev.core.wechat.WX_MSG_REDPACKET
import app.tellev.core.wechat.WX_MSG_TRANSFER
import app.tellev.core.wechat.WX_MSG_VIDEO
import app.tellev.core.wechat.WX_MSG_VOICE
import app.tellev.core.wechat.WechatPromptKit
import app.tellev.core.wechat.WX_ACTION_ACCEPTED
import app.tellev.core.wechat.WX_ACTION_CLAIMED
import app.tellev.core.wechat.WX_ACTION_RETURNED
import app.tellev.core.wechat.WX_MSG_SYSTEM
import app.tellev.core.wechat.WX_CHAT_GROUP
import app.tellev.core.wechat.WX_CHAT_SINGLE
import app.tellev.core.wechat.WX_ME
import app.tellev.core.wechat.WechatReplyAssembler
import app.tellev.core.wechat.WechatData
import app.tellev.core.wechat.personaDiffersFromPhone
import app.tellev.core.wechat.withPersonaCopied
import app.tellev.core.wechat.withoutEmptyStoryFilter
import app.tellev.core.i18n.S
import app.tellev.core.i18n.UiStrings
import app.tellev.core.model.ChatSession
import app.tellev.core.model.WorldBookEntry
import app.tellev.core.wechat.WechatSettings
import app.tellev.core.wechat.WechatSettingsStore
import app.tellev.core.wechat.WechatStore
import app.tellev.core.wechat.WxChat
import app.tellev.core.wechat.WxContact
import app.tellev.core.wechat.WxMessage
import app.tellev.core.wechat.WxMomentComment
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

/**
 * ViewModel of the WeChat phone screen. Owns one phone document (per main chat session) and
 * exposes mutations that persist through [WechatStore]. The phone binds to the most recently
 * active chat session so personas/story context follow whichever story the user is playing.
 */
class WechatViewModel(
    private val dataStore: StDataStore,
    private val comms: WechatComms,
    private val settingsStore: WechatSettingsStore,
    private val store: WechatStore,
    private val secretStore: SecretStore,
    /** Tells the story chat about this phone; null where the story bridge is not wired. */
    private val storyBridge: WechatStoryBridge? = null,
    /** The story's world-book token budget right now (null = unknown), for the injection size note. */
    val storyWorldInfoBudget: () -> Int? = { null },
    /**
     * App 级「使用微信」总开关（App 设置里，运行时镜像在 [app.tellev.TellevGraph]）。
     * 关闭时本 ViewModel 停止故事同步；重新打开的上升沿触发一次补读，把关闭期间
     * 正文里产生的楼层解析进来。
     */
    val enabled: StateFlow<Boolean> = MutableStateFlow(true),
    private val may: (app.tellev.core.plugin.PluginPermission) -> Boolean = { true },
) : ViewModel() {

    private val _data = MutableStateFlow(WechatData())
    val data: StateFlow<WechatData> = _data

    /**
     * The persona the story conversation has picked (passed in by [bindTo]). The phone does
     * NOT read the app live: its user info is its own copy ([WechatData.personaSourceId],
     * [withPersonaCopied]). This only drives the mismatch prompt — when the story switches
     * to another persona or edits the current one, entering 我 asks whether to follow.
     */
    private val _persona = MutableStateFlow<app.tellev.core.model.Persona?>(null)
    val persona: StateFlow<app.tellev.core.model.Persona?> = _persona

    /** Read one phone document as stored — the user info is the phone's own copy. */
    private suspend fun readPhone(id: String): WechatData = store.read(id)

    private suspend fun refreshPhone(id: String) {
        if (_sessionId.value != id) return
        val phone = readPhone(id)
        if (_sessionId.value == id) _data.value = phone
    }

    /**
     * 正文身份与微信存档不一致时给出询问：值 = 正文当前选中的身份。进「我」页时检查
     * （[onMePageEntered]）；选择保持后本轮压下（[keepChatPersona]），重新进页或换人
     * 后若仍不一致会再弹。
     *
     * 「不一致」不只是换人（id 不同）：正文身份的名称/描述改了（id 不变），存档里
     * 拷贝的那份也就过期了，同样要问；微信里手改过的昵称/描述也视为不一致。
     */
    private val _personaMismatch = MutableStateFlow<app.tellev.core.model.Persona?>(null)
    val personaMismatch: StateFlow<app.tellev.core.model.Persona?> = _personaMismatch

    /** 本轮选择「保持」时压下的身份 id；null = 没有压下（进页时清空）。 */
    private var suppressedPersonaId: String? = null

    private fun refreshPersonaMismatch() {
        val persona = _persona.value
        _personaMismatch.value =
            if (persona != null && persona.id != suppressedPersonaId && _data.value.personaDiffersFromPhone(persona)) persona
            else null
    }

    /** Called when the 我 page is entered: a previous 「保持」 suppression ends there. */
    fun onMePageEntered() {
        suppressedPersonaId = null
        refreshPersonaMismatch()
    }

    /** 「跟随正文身份」：把正文选中的身份（昵称+描述）拷贝进微信自有存档。 */
    fun followChatPersona() {
        val persona = _persona.value ?: return
        viewModelScope.launch {
            if (updatePhone { it.withPersonaCopied(persona) }) {
                suppressedPersonaId = null
                refreshPersonaMismatch()
            }
        }
    }

    /** 「保持」：本轮不再询问；界面先弹过「不一致可能影响生成」的警告才走到这。 */
    fun keepChatPersona() {
        suppressedPersonaId = _persona.value?.id
        refreshPersonaMismatch()
    }

    private val _settings = MutableStateFlow(WechatSettings())
    val settings: StateFlow<WechatSettings> = _settings

    /** Main session the phone is bound to; null only before the async init resolves. */
    private val _sessionId = MutableStateFlow<String?>(null)
    val sessionId: StateFlow<String?> = _sessionId

    /** Display info of the bound session (title + character name) for the phone header. */
    private val _sessionInfo = MutableStateFlow<SessionInfo?>(null)
    val sessionInfo: StateFlow<SessionInfo?> = _sessionInfo

    /** Chat id currently generating a reply, or null when idle (typing indicator). */
    private val _busyChatId = MutableStateFlow<String?>(null)
    val busyChatId: StateFlow<String?> = _busyChatId

    /** True while AI contact generation is running. */
    private val _generatingContacts = MutableStateFlow(false)
    val generatingContacts: StateFlow<Boolean> = _generatingContacts

    /** 头像批量进度（done 不含正在出的那张）；null = 没在跑。 */
    data class AvatarBatchProgress(val total: Int, val done: Int)

    private val _generatingAvatars = MutableStateFlow<AvatarBatchProgress?>(null)
    val generatingAvatars: StateFlow<AvatarBatchProgress?> = _generatingAvatars

    /** 正在出图的联系人 id（批量与资料页单发共用），按钮/入口据此转圈。 */
    private val _generatingAvatarIds = MutableStateFlow<Set<String>>(emptySet())
    val generatingAvatarIds: StateFlow<Set<String>> = _generatingAvatarIds

    /**
     * Result popup that outlives leaving the phone: set when AI contact generation settles,
     * shown by WechatScreen's root wherever the user happens to be. If the story session was
     * switched mid-flight the popup is dropped (the result still landed in the session's own
     * phone); consumed on OK.
     */
    data class PendingDialog(val title: String, val message: String)

    private val _pendingDialog = MutableStateFlow<PendingDialog?>(null)
    val pendingDialog: StateFlow<PendingDialog?> = _pendingDialog

    fun consumePendingDialog() {
        _pendingDialog.value = null
    }

    /** One-shot error snackbar text. */
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error

    /**
     * A notice that content was skipped (a story line the phone could not place). Unlike
     * [error] it stays on the phone until the user taps it away: it explains what was lost,
     * and vanishing after a few seconds left the user guessing what the number meant.
     */
    private val _skippedNotice = MutableStateFlow<String?>(null)
    val skippedNotice: StateFlow<String?> = _skippedNotice

    data class SessionInfo(
        val sessionId: String,
        val title: String,
        val characterId: String?,
        /** 会话创建时间（首条楼层的时间）；0 = 未知，「我」页副标题用它。 */
        val createdAtMillis: Long = 0L,
    )

    /** The window the user is looking at; what arrives elsewhere is unread and announced. */
    private val _openChatId = MutableStateFlow<String?>(null)
    val openChatId: StateFlow<String?> = _openChatId

    /**
     * A message that just arrived in a window the user is not looking at (a reply written in
     * the story). Shown as a banner at the top of the phone, like WeChat's own in-app notice.
     */
    data class NewMessageNotice(val chatId: String, val title: String, val preview: String, val seq: Long)

    private val _notice = MutableStateFlow<NewMessageNotice?>(null)
    val notice: StateFlow<NewMessageNotice?> = _notice
    private var noticeSeq = 0L

    /**
     * 用户当前是否在微信 tab（TellevRoot 上报）。决定新消息横幅走页内还是全局：
     * 在 → 页内横幅（WechatScreen）；不在 → 全局队列（app 其它页面顶部）。
     */
    private val _tabActive = MutableStateFlow(false)
    fun setTabActive(active: Boolean) {
        _tabActive.value = active
    }

    /**
     * App 内全局顶部横幅（微信样式）：不在微信 tab 时用户也要看到新单聊/群聊消息与
     * 朋友圈生成成功。一次显示一条（队列 FIFO），同 key 合并：预览换成最新、计数累加。
     * 宿主 [WxGlobalBannerHost] 依次显示、5 秒或点按消失（[dismissGlobalNotice]）。
     */
    data class GlobalNotice(
        val key: String,
        val chatId: String?,
        val title: String,
        val preview: String,
        val count: Int,
        val seq: Long,
    )

    private val _globalNotices = MutableStateFlow<List<GlobalNotice>>(emptyList())
    val globalNotices: StateFlow<List<GlobalNotice>> = _globalNotices

    fun dismissGlobalNotice(seq: Long) {
        _globalNotices.value = _globalNotices.value.filterNot { it.seq == seq }
    }

    private fun enqueueGlobalNotice(key: String, chatId: String?, title: String, preview: String) {
        val list = _globalNotices.value.toMutableList()
        val existing = list.indexOfFirst { it.key == key }
        if (existing >= 0) {
            val old = list[existing]
            list[existing] = old.copy(preview = preview, count = old.count + 1, seq = ++noticeSeq)
        } else {
            list += GlobalNotice(key, chatId, title, preview, 1, ++noticeSeq)
        }
        _globalNotices.value = list
    }

    /** 新消息横幅的路由：人在微信 → 页内；不在 → 全局队列。 */
    private fun announceNewMessage(chatId: String, title: String, preview: String) {
        if (_tabActive.value) {
            _notice.value = NewMessageNotice(chatId, title, preview, ++noticeSeq)
        } else {
            enqueueGlobalNotice("chat:$chatId", chatId, title, preview)
        }
    }

    /** 朋友圈生成成功：无论人在哪都全局横幅（微信页内也显示这一条）。 */
    private fun announceMomentsResult(addedPosts: Int, addedComments: Int) {
        val count = addedPosts + addedComments
        if (count > 0) {
            enqueueGlobalNotice(
                MOMENTS_NOTICE_KEY, null,
                UiStrings.get(S.wx_tab_discover),
                UiStrings.get(S.wx_banner_moments_new, count),
            )
        }
    }

    /** 点朋友圈横幅：请 [app.tellev.feature.wechat.WechatScreen] 打开朋友圈子页。 */
    private val _openMomentsRequest = MutableStateFlow(0)
    val openMomentsRequest: StateFlow<Int> = _openMomentsRequest

    fun requestOpenMoments() {
        _openMomentsRequest.value++
    }

    fun consumeOpenMomentsRequest() {
        if (_openMomentsRequest.value > 0) _openMomentsRequest.value = 0
    }

    /** Where the phone's clock stands, from the story's newest AI floor ([TimeSyncState]). */
    data class TimeSync(val state: TimeSyncState, val clockMillis: Long)

    enum class TimeSyncState {
        /** No clock at all: the phone is read-only until the story (or the user) names a time. */
        UNSYNCED,
        /**
         * The newest AI floor has neither a time tag nor dated blocks; the clock holds the
         * floor before it (the banner asks for a dated floor or a manual time).
         */
        STALE,
        /**
         * The newest AI floor dates the story — a time tag, or dated wechat/moments blocks
         * alone: the clock rule takes the newest of the three, so blocks-only floors are
         * quietly usable and raise no banner.
         */
        SYNCED,
    }

    private val _timeSync = MutableStateFlow(TimeSync(TimeSyncState.UNSYNCED, 0L))
    val timeSync: StateFlow<TimeSync> = _timeSync

    init {
        viewModelScope.launch { _settings.value = settingsStore.load() }
        // 总开关重新打开：补读关闭期间正文里新增或变化的楼层（逐层只读一次的记录
        // 仍在，没读过的层按正常规则导入）。
        var wasEnabled = enabled.value
        viewModelScope.launch {
            enabled.collect { on ->
                if (on && !wasEnabled) resyncStory()
                wasEnabled = on
            }
        }
    }

    /** The conversation the phone should show; the latest [bindTo] wins over earlier ones. */
    private var wantedSession: ChatSession? = null
    private var bindingVersion = 0L
    private val bindMutex = Mutex()

    /**
     * Bind the phone to the conversation open in the chat tab. Contacts, chats and moments are
     * one document per session, so a new session (or another character's session) starts with
     * an empty phone and switching back restores the previous one. With no conversation open
     * the phone shows nothing at all (the screen masks with a hint); its stored document is
     * untouched and comes back when that conversation is opened again.
     */
    fun bindTo(session: ChatSession?, persona: app.tellev.core.model.Persona? = null) {
        val changed = wantedSession?.id != session?.id
        wantedSession = session
        _persona.value = persona
        if (!changed) {
            refreshPersonaMismatch()
            return
        }

        val version = ++bindingVersion
        storySyncJob?.cancel()
        lastSession = null
        storyBridge?.sessionId = null
        _sessionId.value = null
        _sessionInfo.value = null
        _data.value = WechatData()
        _timeSync.value = TimeSync(TimeSyncState.UNSYNCED, 0L)
        _openChatId.value = null
        pendingReveals.clear()
        _notice.value = null
        _globalNotices.value = emptyList()
        _pendingDialog.value = null
        _error.value = null
        _skippedNotice.value = null
        refreshPersonaMismatch()
        if (session == null) return

        viewModelScope.launch {
            bindMutex.withLock {
                if (version != bindingVersion) return@withLock
                val targetId = session.id.ifBlank { DEFAULT_SESSION_ID }
                store.adoptLegacyDefault(targetId)
                store.restoreFromTrash(targetId)
                val phone = readPhone(targetId)
                if (version != bindingVersion) return@withLock
                val target = wantedSession ?: return@withLock
                _sessionInfo.value = SessionInfo(
                    sessionId = targetId,
                    title = target.title,
                    characterId = target.characterId,
                    createdAtMillis = target.messages.firstOrNull()?.createdAtMillis ?: 0L,
                )
                _sessionId.value = targetId
                _data.value = phone
                refreshPersonaMismatch()
                storyBridge?.sessionId = targetId
                lastSession = target
                initializeSessionSettings(target)
                if (version != bindingVersion) return@withLock
                collectOrphanPhones()
                if (version == bindingVersion) lastSession?.let { syncStory(targetId, it.messages, version) }
            }
        }
    }

    /**
     * Give a conversation its own world books and story filter the first time its phone is
     * opened. A new conversation of the same character starts from what the previous
     * conversation of that character had chosen, then goes its own way. The very first one
     * keeps what the phone used app-wide before the split — once, so another character's first
     * conversation does not inherit it.
     */
    private suspend fun initializeSessionSettings(session: ChatSession) {
        val own = _data.value.sessionSettings
        if (own == null) {
            val initial = (previousConversationSettings(session) ?: takeLegacySessionSettings() ?: WechatSessionSettings())
                .withoutEmptyStoryFilter()
            if (_sessionId.value != session.id) return
            updatePhone { current -> if (current.sessionSettings != null) current else current.copy(sessionSettings = initial) }
            return
        }
        // A filter pair that carries nothing — the old seeded default, or what an earlier
        // migration turned it into — goes back to the defaults once (see [withoutEmptyStoryFilter]).
        if (own != own.withoutEmptyStoryFilter()) {
            updateSessionSettings { it.withoutEmptyStoryFilter() }
        }
    }

    /** What the previous conversation of the same character has set, newest conversation first. */
    private suspend fun previousConversationSettings(session: ChatSession): WechatSessionSettings? {
        val characterId = session.characterId ?: return null
        val others = runCatching { dataStore.listChatSessionSummaries(characterId) }.getOrDefault(emptyList())
            .filter { it.id != session.id }
            .sortedByDescending { it.lastMessageAtMillis }
        for (other in others) {
            runCatching { store.read(other.id).sessionSettings }.getOrNull()?.let { return it }
        }
        return null
    }

    private suspend fun takeLegacySessionSettings(): WechatSessionSettings? {
        val settings = _settings.value
        if (settings.legacySessionSettingsMigrated) return null
        val next = settings.copy(legacySessionSettingsMigrated = true)
        settingsStore.save(next)
        _settings.value = next
        return WechatSessionSettings(
            worldBookIds = settings.worldBookIds,
            worldBookExcludedEntries = settings.worldBookExcludedEntries,
            storyContextFloors = settings.storyContextFloors,
            storyContextFilter = settings.storyContextFilter,
            storyContextFilterTags = settings.storyContextFilterTags,
        )
    }

    /**
     * Phones whose conversation no longer exists (a deleted conversation, also through a
     * deleted character) move to the trash. Reversible by design: should a conversation come
     * back, binding it puts its phone back, so a wrong listing costs nothing.
     */
    private suspend fun collectOrphanPhones() {
        val live = runCatching { dataStore.listChatSessionSummaries() }.getOrElse { return }.map { it.id }.toSet()
        for (id in store.listIds()) {
            if (id != DEFAULT_SESSION_ID && id !in live) store.delete(id)
        }
    }

    private var storySyncJob: Job? = null

    /**
     * The story's state changed (a reply finished, a floor was regenerated or deleted). It
     * changes on every streamed token, so the phone waits for it to settle before reading.
     */
    fun onStoryChanged(session: ChatSession?) {
        if (session == null || session.id != wantedSession?.id) return
        wantedSession = session
        val id = _sessionId.value ?: return
        val version = bindingVersion
        lastSession = session
        storySyncJob?.cancel()
        storySyncJob = viewModelScope.launch {
            delay(800)
            syncStory(id, session.messages, version)
        }
    }

    /** The last story state seen; kept so the phone can re-read it when it comes to the front. */
    private var lastSession: ChatSession? = null

    /**
     * The phone came to the foreground: read the story again. Changes that the root's trigger
     * does not see (a floor in the middle edited or deleted) are caught here.
     */
    fun resyncStory() {
        lastSession?.let { onStoryChanged(it) }
    }

    /**
     * Read the story's floors into the phone ([WechatComms.syncWithStory]): the shared clock
     * and the `<wechat>` blocks written in the story. What arrived in a window the user is not
     * looking at stays unread and is announced once.
     */
    private suspend fun syncStory(id: String, messages: List<ChatMessage>, version: Long) {
        if (bindingVersion != version || _sessionId.value != id) return
        // 开关关着时不同步（comms 里也有闸门；这里提前走，避免误报「文档不可读」）。
        if (!enabled.value) return
        val open = _openChatId.value
        val merge = comms.syncWithStory(
            id, messages, readChatId = open, mediaScope = viewModelScope,
            onMediaSettled = {
                // The phone may have been rebound to another conversation meanwhile.
                refreshPhone(id)
            },
        ) ?: run {
            if (bindingVersion == version) reportError(UiStrings.get(S.wx_error_data_unreadable))
            return
        }
        if (bindingVersion != version || _sessionId.value != id) return
        if (merge.changed) {
            when {
                merge.unrouted > 0 -> _skippedNotice.value = UiStrings.get(S.wx_story_unrouted, merge.unrouted)
                merge.unroutedMoments > 0 -> reportMomentsUnrouted(merge.unroutedMoments, merge.skippedMoments)
            }
            val announced = merge.addedPerChat.keys.firstOrNull { it != open }
            if (announced != null) {
                val chat = merge.data.chat(announced)
                val last = chat?.messages?.lastOrNull()
                if (chat != null && last != null) {
                    announceNewMessage(
                        announced,
                        merge.data.chatDisplayName(chat).ifBlank { UiStrings.get(S.wx_chat_unnamed) },
                        messagePreview(last),
                    )
                }
            }
        }
        // Also when nothing changed: the state is the document as stored, never a view that a
        // cancelled sync left behind. The pictures of this merge are still being generated on
        // their own job; each one updates the state as it lands.
        _data.value = merge.data
        // The clock's state follows the story even when nothing else moved: an edit that only
        // added or removed a time tag still changes what the banners must say.
        updateTimeSync(messages)
    }

    /** The notice for skipped moments lines, naming what each one was (up to a few). */
    private fun reportMomentsUnrouted(count: Int, skipped: List<WechatMomentsOps.SkippedLine>) {
        val lines = skipped.take(UNROUTED_NAMED).joinToString(" / ") { line ->
            when (line.kind) {
                WechatMomentsOps.SkippedLine.Kind.POST -> UiStrings.get(S.wx_moments_unrouted_post, line.name)
                WechatMomentsOps.SkippedLine.Kind.LIKE ->
                    UiStrings.get(S.wx_moments_unrouted_like, line.name, "#" + line.post)
                WechatMomentsOps.SkippedLine.Kind.COMMENT ->
                    UiStrings.get(S.wx_moments_unrouted_comment, line.name, "#" + line.post)
            }
        }
        _skippedNotice.value = UiStrings.get(S.wx_moments_unrouted, count, lines)
    }

    /** Re-derive [TimeSync] from the phone's clock and the story's newest AI floor. */
    private fun updateTimeSync(messages: List<ChatMessage>) {
        val data = _data.value
        val scan = WechatReplyAssembler.scanStoryTime(messages)
        _timeSync.value = when {
            !data.timeSynced -> TimeSync(TimeSyncState.UNSYNCED, 0L)
            // 时间规则本来就是三个标签取最大：wechat/moments 块单独给了时间也算同步，
            // 不再弹「推定」横幅；最新一层三层都没有才提示（STALE）。
            scan.latestFloorHasTag || scan.latestFloorInferred -> TimeSync(TimeSyncState.SYNCED, data.nowMillis)
            else -> TimeSync(TimeSyncState.STALE, data.nowMillis)
        }
    }

    /**
     * The user sets the clock by hand (the banner / the time row's dialog). The story's next
     * dated floor wins over it: [WechatData.storyTimeMillis] did not move, so the following
     * sync keeps the manual time — and the one after a story change replaces it, possibly
     * backwards, which the dialog warns about.
     */
    fun setTimeManually(millis: Long) {
        if (millis <= 0L) return
        viewModelScope.launch {
            if (updatePhone { it.copy(nowMillis = millis) }) {
                lastSession?.let { updateTimeSync(it.messages) }
            }
        }
    }

    /** Dismiss the new-message banner (it also dismisses itself after a while). */
    fun dismissNotice() {
        _notice.value = null
    }

    /** One-line preview of a message for lists and the banner. */
    private fun messagePreview(message: WxMessage): String = when (message.type) {
        WX_MSG_IMAGE -> UiStrings.get(S.wx_preview_image)
        WX_MSG_VIDEO -> UiStrings.get(S.wx_preview_video)
        WX_MSG_VOICE -> UiStrings.get(S.wx_preview_voice)
        WX_MSG_REDPACKET -> UiStrings.get(S.wx_preview_redpacket)
        WX_MSG_TRANSFER -> UiStrings.get(S.wx_preview_transfer)
        WX_MSG_LOCATION -> UiStrings.get(S.wx_preview_location)
        WX_MSG_QUOTE -> UiStrings.get(S.wx_preview_quote) + message.text
        else -> message.text
    }

    /** The conversation was deleted in the chat tab: its phone goes with it. */
    suspend fun deletePhone(sessionId: String) {
        if (_sessionId.value == sessionId) storySyncJob?.cancel()
        store.delete(sessionId)
    }

    fun consumeError() {
        _error.value = null
    }

    fun consumeSkippedNotice() {
        _skippedNotice.value = null
    }

    /** Show one message on the phone's snackbar (errors and short confirmations alike). */
    fun reportError(message: String?) {
        if (!message.isNullOrBlank()) _error.value = message
    }

    /** 把裁好的头像字节写进 user/avatars/，回调返回数据根的相对路径（联系人存它）。 */
    fun saveContactAvatar(contactId: String, bytes: ByteArray, onSaved: (String) -> Unit) {
        viewModelScope.launch {
            val rel = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching {
                    val dir = java.io.File(dataStore.layout.root.toFile(), "user/avatars").apply { mkdirs() }
                    val name = "av-${contactId}-${System.currentTimeMillis()}.png"
                    app.tellev.core.storage.DurableFileOps.write(java.io.File(dir, name).toPath(), bytes)
                    "user/avatars/$name"
                }.getOrNull()
            }
            if (rel != null) onSaved(rel)
        }
    }

    /**
     * [WechatStore.update] on the bound session. A document that cannot be read aborts the
     * write and is reported on the snackbar instead of crashing or overwriting the phone.
     */
    private suspend fun updatePhone(transform: (WechatData) -> WechatData): Boolean {
        val id = _sessionId.value ?: return false
        val updated = runCatching { store.patch(id, transform) }.getOrElse {
            reportError(UiStrings.get(S.wx_error_data_unreadable))
            return false
        }
        // The stored document is what the screen shows: the user info is the phone's own copy.
        if (_sessionId.value != id) return false
        _data.value = updated
        return true
    }

    // ----------------------------------------------------------------------
    // Chats
    // ----------------------------------------------------------------------

    fun openChat(chatId: String) {
        _openChatId.value = chatId
        // 揭示动画的条数在 unread 清零前快照（窗口拿不到清零前的状态了）：
        // 未读都在窗口尾部，「最后 N 条」就是新到的消息。
        _data.value.chat(chatId)?.takeIf { it.unread > 0 }?.let { chat ->
            pendingReveals[chatId] = chat.unread.coerceAtMost(chat.messages.size)
        }
        val id = _sessionId.value ?: return
        viewModelScope.launch {
            updatePhone { current ->
                current.copy(chats = current.chats.map {
                    if (it.id == chatId && it.unread > 0) it.copy(unread = 0) else it
                })
            }
        }
    }

    /**
     * 进聊天窗口要逐条揭示的未读条数（[openChat] 快照），取走即清。
     * Null = 这窗口没有待揭示的（已读窗口直接满列表）。
     */
    fun takePendingReveal(chatId: String): Int? = pendingReveals.remove(chatId)

    private val pendingReveals = mutableMapOf<String, Int>()

    /** The user left the chat window: what arrives from now on is unread again. */
    fun closeChat() {
        _openChatId.value = null
    }

    /**
     * Open (creating on first use) the single chat with a contact — the entry action from the
     * contact editor's 发消息 button. [onOpened] receives the chat id on the main thread.
     */
    fun openSingleChat(contactId: String, onOpened: (String) -> Unit) {
        val id = _sessionId.value ?: return
        viewModelScope.launch {
            var chatId = ""
            val stored = updatePhone { current ->
                val existing = current.chats.firstOrNull { it.type == WX_CHAT_SINGLE && it.contactId == contactId }
                // A single chat is the conversation with one contact, so it takes the contact's
                // id (unless something else already holds it, e.g. a chat from an older build).
                chatId = existing?.id ?: contactId.takeIf { id -> current.chats.none { it.id == id } } ?: newChatId()
                if (existing != null) current else current.copy(chats = current.chats + WxChat(
                    id = chatId,
                    type = WX_CHAT_SINGLE,
                    contactId = contactId,
                ))
            }
            if (stored) onOpened(chatId)
        }
    }

    /**
     * Persist the user's message. No reply is requested: the user can send several messages
     * and ask for one reply with [generateReply], or let the story answer instead. With
     * [quote] the message answers an earlier one (long-press → 引用), citing [quoteText].
     */
    fun sendMessage(chatId: String, text: String, quote: WxMessage? = null, quoteText: String = quote?.text.orEmpty()) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        // A message needs a time to be stamped with; before the sync there is none (S0).
        if (!_data.value.timeSynced) {
            reportError(UiStrings.get(S.wx_error_time_not_synced))
            return
        }
        viewModelScope.launch {
            // The message is dated from the phone's shared clock, like everything else.
            val now = _data.value.nowMillis
            updatePhone { current ->
                val message = WechatReplyAssembler.userMessage(current, newMessageId(), trimmed, now, quote, quoteText)
                current.copy(chats = current.chats.map { chat ->
                    if (chat.id != chatId) chat else chat.copy(messages = chat.messages + message)
                })
            }
        }
    }

    /** Change what a message says (long-press → 编辑). Blank text leaves it as it was. */
    fun editMessage(chatId: String, messageId: String, text: String, inner: String? = null) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        viewModelScope.launch {
            updatePhone { WechatReplyAssembler.editedMessage(it, chatId, messageId, trimmed, inner?.trim()) }
        }
    }

    /** Remove a message (long-press → 删除). */
    fun deleteMessage(chatId: String, messageId: String) {
        viewModelScope.launch {
            updatePhone { WechatReplyAssembler.deletedMessage(it, chatId, messageId) }
        }
    }

    /**
     * Reply, in one go, to everything the user sent into [chatId] since its last reply — the
     * 「生成回复」 button. Does nothing while another reply is being generated.
     */
    fun generateReply(chatId: String) {
        val id = _sessionId.value ?: return
        if (_busyChatId.value != null) return
        // Same read-only rule as sending: an unsynced phone cannot hold a conversation.
        if (!_data.value.timeSynced) {
            reportError(UiStrings.get(S.wx_error_time_not_synced))
            return
        }
        viewModelScope.launch { runReply(id, chatId) }
    }

    /** Manual media retry from a failed bubble. */
    fun retryMedia(chatId: String, messageId: String) {
        val id = _sessionId.value ?: return
        viewModelScope.launch {
            comms.generateMedia(id, chatId, messageId)
            refreshPhone(id)
        }
    }

    /** The user opened a red packet. */
    fun claimRedpacket(chatId: String, messageId: String) = actOnMessage(chatId, messageId, WX_ACTION_CLAIMED)

    /** The user accepted (or returned) a transfer. */
    fun answerTransfer(chatId: String, messageId: String, accept: Boolean) =
        actOnMessage(chatId, messageId, if (accept) WX_ACTION_ACCEPTED else WX_ACTION_RETURNED)

    /**
     * Mark the user's action on a red packet / transfer and leave a system line behind it, so
     * the bubble shows the outcome and the model — who sees that line in the chat history —
     * knows it happened.
     */
    private fun actOnMessage(chatId: String, messageId: String, action: String) {
        viewModelScope.launch {
            // The persisted notice names the user as the phone shows them (inherited persona
            // name when no nickname is stored) — the transform itself is not suspend.
            val myName = _data.value.userInfo.nickname
            updatePhone { current ->
                val chat = current.chats.firstOrNull { it.id == chatId } ?: return@updatePhone current
                val message = chat.messages.firstOrNull { it.id == messageId } ?: return@updatePhone current
                if (message.actionState.isNotEmpty()) return@updatePhone current
                val sender = if (message.senderId == WX_ME) myName
                else current.contact(message.senderId)?.displayName() ?: message.senderName
                val notice = when (action) {
                    WX_ACTION_CLAIMED -> UiStrings.get(S.wx_sys_redpacket_claimed, sender)
                    WX_ACTION_ACCEPTED -> UiStrings.get(S.wx_sys_transfer_accepted, sender)
                    else -> UiStrings.get(S.wx_sys_transfer_returned, sender)
                }
                val acted = message.copy(actionState = action)
                val messages = chat.messages.map { if (it.id == messageId) acted else it } + WxMessage(
                    id = newMessageId(),
                    senderId = "",
                    type = WX_MSG_SYSTEM,
                    text = notice,
                    // The notice sits on the story's timeline, not the real one.
                    createdAtMillis = current.nowMillis,
                )
                current.copy(chats = current.chats.map { if (it.id == chatId) chat.copy(messages = messages) else it })
            }
        }
    }

    private suspend fun runReply(sessionId: String, chatId: String) {
        _busyChatId.value = chatId
        // 落地那一刻再看人在不在窗口（点下按钮后可能已经退出）：不在 = 未读 + 横幅。
        // 配图在 viewModelScope 里后台生成：busy 在文字落地时即解除，不等 ComfyUI；
        // 每张图出完刷新一次数据，气泡从占位变图。
        val result = comms.replyToChat(
            sessionId, chatId,
            windowOpen = { _sessionId.value == sessionId && _openChatId.value == chatId },
            mediaScope = viewModelScope,
            onMediaSettled = { refreshPhone(sessionId) },
        )
        _busyChatId.value = null
        if (_sessionId.value != sessionId) return
        val data = readPhone(sessionId)
        if (_sessionId.value != sessionId) return
        if (!result.ok) reportError(result.error)
        _data.value = data
        if (result.ok && _openChatId.value != chatId) {
            val chat = data.chat(chatId)
            val last = chat?.messages?.lastOrNull()
            if (chat != null && last != null) {
                announceNewMessage(
                    chatId,
                    data.chatDisplayName(chat).ifBlank { UiStrings.get(S.wx_chat_unnamed) },
                    messagePreview(last),
                )
            }
        }
    }

    fun deleteChat(chatId: String) {
        val id = _sessionId.value ?: return
        viewModelScope.launch {
            updatePhone { current ->
                current.copy(chats = current.chats.filterNot { it.id == chatId })
            }
        }
    }

    // ----------------------------------------------------------------------
    // Moments
    // ----------------------------------------------------------------------

    /** True while a moments request (refresh or 生成互动) is running. */
    private val _busyMoments = MutableStateFlow(false)
    val busyMoments: StateFlow<Boolean> = _busyMoments

    /** The user entered the moments page: the unseen posts have been seen. */
    fun markMomentsSeen() {
        if (_data.value.momentsUnread <= 0) return
        viewModelScope.launch {
            updatePhone { it.copy(momentsUnread = 0) }
        }
    }

    /** The user publishes a text post (v1), dated from the phone clock, awaiting interactions. */
    fun publishMoment(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        if (!_data.value.timeSynced) {
            reportError(UiStrings.get(S.wx_error_time_not_synced))
            return
        }
        viewModelScope.launch {
            val now = _data.value.nowMillis
            updatePhone { current -> WechatMomentsOps.userPost(current, newMomentPostId(), trimmed, now) }
        }
    }

    /** The like of the user's own on a post, toggled. */
    fun toggleMomentLike(postId: String) {
        viewModelScope.launch { updatePhone { WechatMomentsOps.toggleMyLike(it, postId) } }
    }

    /** The user comments (or replies to [replyTo]) under a post; the post's author now owes a reply. */
    fun commentMoment(postId: String, text: String, replyTo: WxMomentComment? = null) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        if (!_data.value.timeSynced) {
            reportError(UiStrings.get(S.wx_error_time_not_synced))
            return
        }
        viewModelScope.launch {
            val now = _data.value.nowMillis
            updatePhone {
                WechatMomentsOps.userComment(it, postId, newMomentCommentId(), trimmed, now, replyTo?.id.orEmpty())
            }
        }
    }

    /** Change what a post says (long-press → 编辑). */
    fun editMomentPost(postId: String, text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        viewModelScope.launch { updatePhone { WechatMomentsOps.editedPost(it, postId, trimmed) } }
    }

    /** Remove a post; its comments go with it. */
    fun deleteMomentPost(postId: String) {
        viewModelScope.launch { updatePhone { WechatMomentsOps.deletedPost(it, postId) } }
    }

    /** Change what a comment says (long-press → 编辑). */
    fun editMomentComment(postId: String, commentId: String, text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        viewModelScope.launch { updatePhone { WechatMomentsOps.editedComment(it, postId, commentId, trimmed) } }
    }

    /** Remove a comment; the replies to it go with it. */
    fun deleteMomentComment(postId: String, commentId: String) {
        viewModelScope.launch { updatePhone { WechatMomentsOps.deletedComment(it, postId, commentId) } }
    }

    /**
     * 下拉刷新: ask the model for 1–3 contacts' new posts. Always triggered from the moments
     * page, so what arrives there is seen at once (nothing is counted unread).
     */
    fun refreshMoments() {
        val id = _sessionId.value ?: return
        if (_busyMoments.value) return
        if (!_data.value.timeSynced) {
            reportError(UiStrings.get(S.wx_error_time_not_synced))
            return
        }
        viewModelScope.launch {
            _busyMoments.value = true
            // 配图后台生成：busy 只盖住 LLM 请求，图出完一张刷新一次。
            val result = comms.refreshMoments(
                id, countUnread = false,
                mediaScope = viewModelScope,
                onMediaSettled = { refreshPhone(id) },
            )
            _busyMoments.value = false
            if (_sessionId.value != id) return@launch
            if (result.ok) announceMomentsResult(result.addedPosts, result.addedComments)
            reportMomentsResult(result)
            refreshPhone(id)
        }
    }

    /** The 待互动 bar's button: interactions for the user's posts and comments. */
    fun generateMomentInteractions() {
        val id = _sessionId.value ?: return
        if (_busyMoments.value) return
        if (!_data.value.timeSynced) {
            reportError(UiStrings.get(S.wx_error_time_not_synced))
            return
        }
        viewModelScope.launch {
            _busyMoments.value = true
            // 配图后台生成：busy 只盖住 LLM 请求，图出完一张刷新一次。
            val result = comms.generateMomentInteractions(
                id,
                mediaScope = viewModelScope,
                onMediaSettled = { refreshPhone(id) },
            )
            _busyMoments.value = false
            if (_sessionId.value != id) return@launch
            if (result.ok && result.addedLikes == 0 && result.addedComments == 0) {
                // The round settled nothing: the markers stay and the button can be pressed again.
                reportError(UiStrings.get(S.wx_moments_no_interaction))
            } else {
                if (result.ok) announceMomentsResult(result.addedPosts, result.addedComments)
                reportMomentsResult(result)
            }
            refreshPhone(id)
        }
    }

    /** A skipped-block notice, like the chat routing's. */
    private fun reportMomentsResult(result: WechatComms.MomentsResult) {
        if (!result.ok) {
            reportError(result.error)
        } else if (result.unrouted > 0) {
            reportMomentsUnrouted(result.unrouted, result.skipped)
        }
    }

    /** Manual retry of a failed moments picture (from the image slot itself). */
    fun retryMomentMedia(postId: String, imageId: String) {
        val id = _sessionId.value ?: return
        viewModelScope.launch {
            comms.generateMomentMedia(id, postId, imageId)
            refreshPhone(id)
        }
    }

    // ----------------------------------------------------------------------
    // Contacts & groups
    // ----------------------------------------------------------------------

    fun saveContact(contact: WxContact) {
        val id = _sessionId.value ?: return
        viewModelScope.launch {
            updatePhone { current ->
                val exists = current.contacts.any { it.id == contact.id }
                val contacts = if (exists) {
                    current.contacts.map { if (it.id == contact.id) contact else it }
                } else {
                    current.contacts + contact
                }
                current.copy(contacts = contacts)
            }
        }
    }

    fun deleteContact(contactId: String) {
        val id = _sessionId.value ?: return
        viewModelScope.launch {
            val previous = readPhone(id).contact(contactId)
            updatePhone { current ->
                // The contact's feed presence leaves with them: their posts, likes and comments.
                WechatMomentsOps.cleanupRemovedContacts(
                    current.copy(
                        contacts = current.contacts.filterNot { it.id == contactId },
                        chats = current.chats.filterNot { chat ->
                            chat.type == WX_CHAT_SINGLE && chat.contactId == contactId
                        },
                    ),
                    setOf(contactId),
                )
            }
            // 头像文件随联系人一起删，别堆在 user/avatars/ 里。
            previous?.let { deleteAvatarFiles(listOf(it.avatarPath, it.avatarOriginalPath)) }
        }
    }

    fun createGroup(name: String, memberIds: List<String>) {
        if (memberIds.isEmpty()) return
        val id = _sessionId.value ?: return
        viewModelScope.launch {
            val now = System.currentTimeMillis()
            updatePhone { current ->
                if (current.chats.any { it.type == WX_CHAT_GROUP && it.groupName == name }) {
                    return@updatePhone current
                }
                current.copy(chats = current.chats + WxChat(
                    id = newChatId(),
                    type = WX_CHAT_GROUP,
                    groupName = name,
                    memberIds = memberIds,
                ))
            }
        }
    }

    /** Group info edits (name / members) applied to the stored chat; messages are kept. */
    fun saveGroup(chat: WxChat) {
        val id = _sessionId.value ?: return
        viewModelScope.launch {
            updatePhone { current ->
                current.copy(chats = current.chats.map { if (it.id == chat.id) chat else it })
            }
        }
    }

    /**
     * Generate the phone's contacts from the attached world books and replace the previous
     * AI-generated set in one go. Manual contacts stay (and win over a generated one with the
     * same name); an AI contact that is not generated any more leaves together with its single
     * chat, while a regenerated one keeps its id, chats and user edits like avatar or blocking.
     * [onDone] receives the number of contacts now on the phone, or null when the request
     * failed (nothing is touched in that case).
     */
    /**
     * AI 联系人生成：入口行上转圈（[generatingContacts]），完成/失败经 [pendingDialog]
     * 弹窗——用户已切出微信时先暂存，重新进入立刻弹出；期间切换了正文会话则丢弃弹窗
     * （结果仍写入发起时的那个会话手机）。
     */
    fun regenerateContacts() {
        val id = _sessionId.value ?: return
        _generatingContacts.value = true
        viewModelScope.launch {
            val result = comms.generateContacts(id)
            var failure = result.error
            var count = 0
            var removedOld: List<WxContact> = emptyList()
            var stored = false
            // A generation that cannot be stored counts as failed: the popup must not
            // report success while the contact list is untouched.
            if (failure == null) {
                removedOld = readPhone(id).contacts.filter { it.source == "ai" }
                stored = runCatching {
                    store.patch(id) { WechatContactMerge.replaceAiContacts(it, result.contacts) }
                }.isSuccess
                if (stored) {
                    count = result.contacts.size
                    refreshPhone(id)
                } else {
                    failure = UiStrings.get(S.wx_error_data_unreadable)
                }
            }
            _generatingContacts.value = false
            if (stored) {
                // 这次不再出现的 AI 联系人连同它的头像文件一起清掉；新生成的随后自动补头像。
                val keptIds = result.contacts.map { it.id }.toSet()
                deleteAvatarFiles(removedOld.filter { it.id !in keptIds }.flatMap { listOf(it.avatarPath, it.avatarOriginalPath) })
                startAutoAvatars(id, result.contacts)
            }
            if (_sessionId.value == id) {
                _pendingDialog.value = if (failure == null) {
                    PendingDialog(UiStrings.get(S.wx_ai_done_title), UiStrings.get(S.wx_ai_done, count))
                } else {
                    PendingDialog(UiStrings.get(S.wx_ai_failed_title), failure)
                }
            }
        }
    }

    // ----------------------------------------------------------------------
    // AI contact avatars
    // ----------------------------------------------------------------------

    /** 删掉数据根下换下来的头像文件（只动 user/avatars/ 里的），失败忽略。 */
    private fun deleteAvatarFiles(paths: Collection<String>) {
        val stale = paths.filter { it.startsWith("user/avatars/") }
        if (stale.isEmpty()) return
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val root = dataStore.layout.root.toFile()
            for (rel in stale) runCatching { java.io.File(root, rel).delete() }
        }
    }

    /** 批量写回提示词（联系人 id → 提示词）。 */
    private suspend fun applyAvatarPrompts(sessionId: String, prompts: Map<String, String>): Boolean {
        if (prompts.isEmpty()) return true
        return runCatching {
            store.patch(sessionId) { current ->
                current.copy(contacts = current.contacts.map { c ->
                    prompts[c.id]?.let { c.copy(avatarPrompt = it) } ?: c
                })
            }
        }.isSuccess
    }

    /**
     * 落一张生成好的头像：写 avatarPath / avatarOriginalPath（可选顺带写提示词），换下的
     * 旧头像与旧原图的文件一起删。返回是否写入成功。
     */
    private suspend fun applyGeneratedAvatar(
        sessionId: String,
        contactId: String,
        originalPath: String,
        avatarPath: String,
        prompt: String? = null,
    ): Boolean {
        val previous = runCatching { readPhone(sessionId).contact(contactId) }.getOrNull()
        val ok = runCatching {
            store.patch(sessionId) { current ->
                current.copy(contacts = current.contacts.map { c ->
                    if (c.id != contactId) c else c.copy(
                        avatarPath = avatarPath,
                        avatarOriginalPath = originalPath,
                        avatarPrompt = prompt ?: c.avatarPrompt,
                    )
                })
            }
        }.isSuccess
        if (ok) {
            deleteAvatarFiles(
                previous?.let { listOf(it.avatarPath, it.avatarOriginalPath) }.orEmpty().filter {
                    it.isNotBlank() && it != avatarPath && it != originalPath
                },
            )
            refreshPhone(sessionId)
        }
        return ok
    }

    /**
     * AI 联系人落盘后自动补头像：只针对没提示词、没头像、没关联角色卡的联系人；生图
     * 没配置就静默跳过。
     */
    private fun startAutoAvatars(sessionId: String, generated: List<WxContact>) {
        val autoIds = generated
            .filter { it.avatarPrompt.isBlank() && it.avatarPath.isBlank() && it.characterId.isBlank() }
            .map { it.id }
        if (autoIds.isEmpty()) return
        viewModelScope.launch {
            if (!comms.imageGenerationReady()) return@launch
            if (_sessionId.value == sessionId) generateAvatarsBatch(autoIds)
        }
    }

    /**
     * 资料页「AI 生成头像 / 重新生成」：提示词为空时先让 AI 写一条（微信服务商，一次
     * 请求只写这一个联系人），然后按提示词出图。[promptOverride] 是资料页提示词框的
     * 当前内容——用户改了还没保存也按改后的来，出图成功时一并写进存档。提示词与头像
     * 立即落档，其它字段仍要点保存；失败走 snackbar，不打断资料页。[onDone] 带新的
     * 头像/原图相对路径（失败时为空串），资料页用它即时刷新预览。
     */
    fun generateContactAvatar(
        contactId: String,
        promptOverride: String? = null,
        onDone: (ok: Boolean, avatarPath: String, originalPath: String) -> Unit = { _, _, _ -> },
    ) {
        val id = _sessionId.value ?: return
        if (_generatingContacts.value || _generatingAvatars.value != null) return
        if (contactId in _generatingAvatarIds.value) return
        _generatingAvatarIds.value = _generatingAvatarIds.value + contactId
        val override = promptOverride?.trim().orEmpty()
        viewModelScope.launch {
            var resultOk = false
            var resultAvatar = ""
            var resultOriginal = ""
            try {
                var prompt = override.ifEmpty { readPhone(id).contact(contactId)?.avatarPrompt.orEmpty().trim() }
                if (prompt.isEmpty()) {
                    val contact = readPhone(id).contact(contactId) ?: return@launch
                    val written = comms.generateAvatarPrompts(id, listOf(contact))
                    written.error?.let { reportError(it); return@launch }
                    prompt = written.prompts[contactId]?.trim().orEmpty()
                    if (prompt.isEmpty()) {
                        reportError(UiStrings.get(S.wx_error_contact_parse))
                        return@launch
                    }
                    if (!applyAvatarPrompts(id, mapOf(contactId to prompt))) {
                        reportError(UiStrings.get(S.wx_error_data_unreadable))
                        return@launch
                    }
                }
                val image = comms.generateContactAvatar(id, contactId, prompt)
                if (applyGeneratedAvatar(id, contactId, image.originalPath, image.avatarPath, prompt = override.ifEmpty { null })) {
                    resultOk = true
                    resultAvatar = image.avatarPath
                    resultOriginal = image.originalPath
                } else {
                    reportError(UiStrings.get(S.wx_error_data_unreadable))
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                reportError(e.message ?: UiStrings.get(S.wx_error_generation_failed))
            } finally {
                _generatingAvatarIds.value = _generatingAvatarIds.value - contactId
                onDone(resultOk, resultAvatar, resultOriginal)
            }
        }
    }

    /** 头像批量弹窗打开时刷新一次生图可用性（设置页随时可改）。 */
    fun refreshAvatarMediaReady() {
        viewModelScope.launch { _avatarMediaReady.value = comms.imageGenerationReady() }
    }

    private val _avatarMediaReady = MutableStateFlow(false)
    val avatarMediaReady: StateFlow<Boolean> = _avatarMediaReady

    /**
     * 头像批量：先让 AI 一次写完整批的提示词（世界书只发一遍），再逐个出图。失败互不
     * 拖累：提示词整体失败时整批停下；单张出图失败只计失败数，提示词已存，下次补图。
     * 结束经 [pendingDialog] 弹窗（切出微信先暂存，回来即弹；换了正文会话则不弹）。
     */
    fun generateAvatarsBatch(contactIds: List<String>) {
        val id = _sessionId.value ?: return
        val ids = contactIds.toSet()
        if (ids.isEmpty()) return
        if (_generatingContacts.value || _generatingAvatars.value != null) return
        _generatingAvatars.value = AvatarBatchProgress(ids.size, 0)
        viewModelScope.launch {
            var ok = 0
            var fatalMessage: String? = null
            try {
                // 1) 没提示词的一次写完（世界书只发一遍）。
                val missing = readPhone(id).contacts.filter { it.id in ids && it.avatarPrompt.isBlank() }
                if (missing.isNotEmpty()) {
                    val written = comms.generateAvatarPrompts(id, missing)
                    fatalMessage = when {
                        written.error != null && written.prompts.isEmpty() -> written.error
                        !applyAvatarPrompts(id, written.prompts) -> UiStrings.get(S.wx_error_data_unreadable)
                        else -> null
                    }
                }
                // 2) 逐个出图；写到一半模型漏掉的联系人算失败。
                if (fatalMessage == null) {
                    val withPrompts = readPhone(id).contacts.filter { it.id in ids && it.avatarPrompt.isNotBlank() }
                    for (contact in withPrompts) {
                        _generatingAvatars.value = AvatarBatchProgress(ids.size, ok)
                        _generatingAvatarIds.value = _generatingAvatarIds.value + contact.id
                        try {
                            val image = comms.generateContactAvatar(id, contact.id, contact.avatarPrompt.trim())
                            if (applyGeneratedAvatar(id, contact.id, image.originalPath, image.avatarPath)) ok += 1
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            // 单张失败只计数：提示词还在，重开批量勾上它补图即可。
                        } finally {
                            _generatingAvatarIds.value = _generatingAvatarIds.value - contact.id
                        }
                    }
                }
            } finally {
                _generatingAvatars.value = null
            }
            val failed = ids.size - ok
            if (_sessionId.value == id) {
                _pendingDialog.value = if (ok > 0 && fatalMessage == null) {
                    PendingDialog(UiStrings.get(S.wx_avatar_done_title), UiStrings.get(S.wx_avatar_done, ok, failed))
                } else {
                    PendingDialog(
                        UiStrings.get(S.wx_avatar_failed_title),
                        fatalMessage ?: UiStrings.get(S.wx_error_generation_failed),
                    )
                }
            }
        }
    }

    // ----------------------------------------------------------------------
    // Profile
    // ----------------------------------------------------------------------

    /**
     * 「我」的头像：[path] 可以是数据根的相对路径（上传裁剪后的 PNG），或
     * `builtin:<n>`（内置默认头像，见 [WX_DEFAULT_AVATARS]）。换掉上一张自上传
     * 的文件时顺带删除，避免 user/avatars/ 里堆积旧图。
     */
    fun setMeAvatar(path: String, onDone: (Boolean) -> Unit = {}) {
        val id = _sessionId.value ?: return
        viewModelScope.launch {
            val previous = _data.value.userInfo.avatarPath
            val ok = updatePhone { it.copy(userInfo = it.userInfo.copy(avatarPath = path)) }
            if (ok && previous.startsWith("user/avatars/av-me-")) {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    runCatching { java.io.File(dataStore.layout.root.toFile(), previous).delete() }
                }
            }
            onDone(ok)
        }
    }

    /** 把裁好的头像字节写进 user/avatars/av-me-*.png 并记进 userInfo.avatarPath。 */
    fun saveMeAvatar(bytes: ByteArray, onDone: (Boolean) -> Unit = {}) {
        val id = _sessionId.value ?: return
        viewModelScope.launch {
            val rel = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching {
                    val dir = java.io.File(dataStore.layout.root.toFile(), "user/avatars").apply { mkdirs() }
                    val name = "av-me-${System.currentTimeMillis()}.png"
                    app.tellev.core.storage.DurableFileOps.write(java.io.File(dir, name).toPath(), bytes)
                    "user/avatars/$name"
                }.getOrNull()
            }
            if (rel == null) {
                reportError(UiStrings.get(S.wx_error_data_unreadable))
                onDone(false)
            } else {
                if (_sessionId.value == id) setMeAvatar(rel, onDone) else onDone(false)
            }
        }
    }

    /** Persist the user's WeChat nickname into the bound session document. */
    fun setNickname(name: String) {
        val id = _sessionId.value ?: return
        viewModelScope.launch {
            updatePhone { current ->
                current.copy(userInfo = current.userInfo.copy(nickname = name.trim()))
            }
        }
    }

    /**
     * 「我」的角色描述：微信自有存档，填什么注入什么（聊天与朋友圈 prompt 的
     * 「用户描述」段）。跟随正文身份会整体覆盖它。
     */
    fun setUserDescription(description: String) {
        val id = _sessionId.value ?: return
        viewModelScope.launch {
            updatePhone { current ->
                current.copy(userInfo = current.userInfo.copy(description = description.trim()))
            }
        }
    }

    // ----------------------------------------------------------------------
    // Settings
    // ----------------------------------------------------------------------

    fun saveSettings(settings: WechatSettings) {
        viewModelScope.launch {
            if (!may(PluginPermission.SETTINGS_MANAGE)) return@launch
            val old = settingsStore.loadStrict()
            if ((old.apiMode != settings.apiMode || old.customBaseUrl != settings.customBaseUrl ||
                    old.customModel != settings.customModel || old.customChatPath != settings.customChatPath ||
                    old.customModelsPath != settings.customModelsPath) &&
                (!may(PluginPermission.PROVIDER_MANAGE) || !may(PluginPermission.SECRETS_MANAGE) ||
                    !may(PluginPermission.NETWORK))) return@launch
            settingsStore.save(settings)
            _settings.value = settings
        }
    }

    /** A world book as the settings picker shows it: id, name and its entries (for per-entry picks). */
    data class WorldBookOption(val id: String, val name: String, val entries: List<WorldBookEntry>)

    /** World book options for the settings picker, entries included. */
    fun listWorldBookOptions(onLoaded: (List<WorldBookOption>) -> Unit) {
        viewModelScope.launch {
            if (!may(PluginPermission.WORLDBOOK_READ)) { onLoaded(emptyList()); return@launch }
            val options = runCatching {
                dataStore.listWorldBooks().map { book ->
                    WorldBookOption(id = book.id, name = book.name, entries = book.entries)
                }
            }.getOrDefault(emptyList())
            onLoaded(options)
        }
    }

    /** Change this conversation's own phone settings (world books, story filter). */
    fun updateSessionSettings(transform: (WechatSessionSettings) -> WechatSessionSettings) {
        viewModelScope.launch {
            updatePhone { current ->
                current.copy(sessionSettings = transform(current.sessionSettings ?: WechatSessionSettings()))
            }
        }
    }

    /**
     * Check or uncheck one world book entry for this conversation. The book's own enabled flag
     * is not touched; the choice lives in [WechatSessionSettings.worldBookExcludedEntries].
     */
    fun setWorldEntryExcluded(bookId: String, entryId: String, excluded: Boolean) {
        updateSessionSettings { own ->
            val before = own.worldBookExcludedEntries[bookId].orEmpty()
            val after = if (excluded) (before + entryId).distinct() else before - entryId
            val map = if (after.isEmpty()) own.worldBookExcludedEntries - bookId else own.worldBookExcludedEntries + (bookId to after)
            own.copy(worldBookExcludedEntries = map)
        }
    }

    /**
     * Character counts the story context would carry for the settings page: the selected floors
     * before the filter and after it. Takes the page's draft values, saved or not.
     */
    suspend fun storyContextSizes(floors: Int, mode: String, tagsRaw: String): Pair<Int, Int> {
        val id = _sessionId.value ?: return 0 to 0
        val messages = runCatching { dataStore.readChatSession(id).messages }.getOrDefault(emptyList())
        return WechatPromptKit.storySizes(
            messages, floors, mode, WechatPromptKit.parseStoryFilterTags(tagsRaw),
        )
    }

    /**
     * The story lines a request would carry under the settings page's draft values, oldest
     * first — the full text of the request's 【最近剧情】 block, for the preview page.
     */
    suspend fun storyPreview(floors: Int, mode: String, tagsRaw: String): List<String> {
        val id = _sessionId.value ?: return emptyList()
        val messages = runCatching { dataStore.readChatSession(id).messages }.getOrDefault(emptyList())
        return WechatPromptKit.storyLines(
            messages, floors, mode, WechatPromptKit.parseStoryFilterTags(tagsRaw),
        )
    }

    /**
     * The closed tags the most recent AI floor carries, for the story settings page's tag
     * picker: the user taps the tags instead of typing them.
     */
    suspend fun storySuggestedTags(): List<String> {
        val id = _sessionId.value ?: return emptyList()
        val messages = runCatching { dataStore.readChatSession(id).messages }.getOrDefault(emptyList())
        val latest = messages
            .lastOrNull { it.role == MessageRole.Character && it.content.isNotBlank() }
            ?: return emptyList()
        return WechatPromptKit.scanClosedStoryTags(latest.content)
    }

    /** 独立 API 的密钥（SecretStore，不进设置 json）。 */
    fun loadCustomApiKey(onLoaded: (String) -> Unit) {
        viewModelScope.launch {
            if (!may(PluginPermission.SECRETS_MANAGE) || !may(PluginPermission.PROVIDER_MANAGE)) {
                onLoaded("")
                return@launch
            }
            onLoaded(runCatching { secretStore.readSecret(WX_CUSTOM_API_KEY_SECRET_ID) }.getOrNull().orEmpty())
        }
    }

    fun saveCustomApiKey(key: String) {
        viewModelScope.launch {
            if (!may(PluginPermission.SECRETS_MANAGE) || !may(PluginPermission.PROVIDER_MANAGE)) return@launch
            runCatching {
                val trimmed = key.trim()
                if (trimmed.isEmpty()) {
                    secretStore.deleteSecret(WX_CUSTOM_API_KEY_SECRET_ID)
                } else {
                    secretStore.putSecret(WX_CUSTOM_API_KEY_SECRET_ID, trimmed)
                }
            }
        }
    }

    /** 用页面当前填的字段测独立 API 连接（不必先保存），复用适配器的 checkStatus。 */
    fun testCustomApi(
        baseUrl: String,
        key: String,
        model: String,
        modelsPath: String,
        chatPath: String,
        onResult: (app.tellev.core.provider.ProviderStatus) -> Unit,
    ) {
        viewModelScope.launch {
            if (baseUrl.isBlank() || !may(PluginPermission.PROVIDER_MANAGE) ||
                !may(PluginPermission.NETWORK) || !may(PluginPermission.SECRETS_MANAGE)) {
                onResult(app.tellev.core.provider.ProviderStatus(false, UiStrings.get(S.wx_api_need_baseurl)))
                return@launch
            }
            val config = comms.customApiConfig(baseUrl, key, model, modelsPath, chatPath)
            onResult(comms.testCustomApi(config))
        }
    }

    /** 用页面当前填的字段拉模型列表。 */
    fun fetchCustomModels(
        baseUrl: String,
        key: String,
        modelsPath: String,
        onModels: (Result<List<String>>) -> Unit,
    ) {
        viewModelScope.launch {
            if (baseUrl.isBlank() || !may(PluginPermission.PROVIDER_MANAGE) ||
                !may(PluginPermission.NETWORK) || !may(PluginPermission.SECRETS_MANAGE)) {
                onModels(Result.failure(IllegalStateException(UiStrings.get(S.wx_api_need_baseurl))))
                return@launch
            }
            val config = comms.customApiConfig(baseUrl, key, "", modelsPath, "/v1/chat/completions")
            onModels(comms.fetchCustomModels(config))
        }
    }

    companion object {
        /** 朋友圈类横幅的队列 key（同 key 合并计数）。 */
        const val MOMENTS_NOTICE_KEY = "moments"

        /** Pseudo session when the app has no chat sessions yet; the phone still works. */
        private const val DEFAULT_SESSION_ID = "default"

        /** Skipped moments lines the notice names at most. */
        private const val UNROUTED_NAMED = 5

        fun newMessageId() = "wxm-${System.currentTimeMillis()}-${UUID.randomUUID().toString().substring(0, 6)}"
        fun newChatId() = "wxc-${System.currentTimeMillis()}-${UUID.randomUUID().toString().substring(0, 6)}"
        fun newMomentPostId() = "wxp-${System.currentTimeMillis()}-${UUID.randomUUID().toString().substring(0, 6)}"
        fun newMomentCommentId() = "wxc-${System.currentTimeMillis()}-${UUID.randomUUID().toString().substring(0, 6)}"
    }
}

class WechatViewModelFactory(
    private val dataStore: StDataStore,
    private val comms: WechatComms,
    private val settingsStore: WechatSettingsStore,
    private val store: WechatStore,
    private val secretStore: SecretStore,
    private val storyBridge: WechatStoryBridge? = null,
    private val storyWorldInfoBudget: () -> Int? = { null },
    private val enabled: StateFlow<Boolean> = MutableStateFlow(true),
    private val may: (app.tellev.core.plugin.PluginPermission) -> Boolean = { true },
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T =
        WechatViewModel(dataStore, comms, settingsStore, store, secretStore, storyBridge, storyWorldInfoBudget, enabled, may) as T
}
