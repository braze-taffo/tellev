package app.tellev.core.wechat

import app.tellev.core.model.ChatMessage
import app.tellev.core.model.ChatSession
import app.tellev.core.model.MessageRole
import app.tellev.core.model.TELLEV_BRANCH_META_KEY
import app.tellev.core.model.TELLEV_ORIGIN_KEY
import app.tellev.core.model.TELLEV_ORIGIN_WECHAT_BRANCH
import app.tellev.core.model.WorldBookEntry
import app.tellev.core.prompt.WorldInfoPosition
import app.tellev.core.storage.StDataStore
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.UUID

/** 分支挂靠对象类型：正式联系人 [WxContact.id]。 */
const val WX_BRANCH_PROTAGONIST_CONTACT = "contact"

/** 分支挂靠对象类型：附近的人 [WxNearbyPerson.id]（一人一 id 体系，转正不改 id）。 */
const val WX_BRANCH_PROTAGONIST_NEARBY = "nearby"

/** 分支挂靠对象类型：群聊 [WxChat.id]（动态里发起的活动群等，群聊窗口 ⋯ 菜单进入）。 */
const val WX_BRANCH_PROTAGONIST_GROUP = "group"

/** 分支会话标题前缀（列表展示用）。 */
const val WX_BRANCH_TITLE_PREFIX = "剧情分支 · "

/**
 * 正文注入的「分支静音」（2026-12-27 拍板）：主角 [protagonistId] 在微信存档里的聊天，
 * 从分支创建时刻 [cutoffMillis] 起不再注入正文剧情，直到该分支的未合并楼层全部并入
 * 主线（[WechatStoryBranchSummary.hasUnmergedFloors] 为假）——发起分支后的聊天不发给
 * 正文，合并回正文后按通用注入规则（条数/天数）继续。
 */
data class WxStoryBranchMute(
    val protagonistKind: String,
    val protagonistId: String,
    val cutoffMillis: Long,
)

/** 该聊天窗口是否属于静音主角（私聊认 contactId / nearbyPersonId，群聊认 chat.id）。 */
fun branchMuteMatchesChat(chat: WxChat, mute: WxStoryBranchMute): Boolean = when (mute.protagonistKind) {
    WX_BRANCH_PROTAGONIST_GROUP -> chat.type == WX_CHAT_GROUP && chat.id == mute.protagonistId
    else -> chat.type == WX_CHAT_SINGLE &&
        (chat.contactId == mute.protagonistId || chat.nearbyPersonId == mute.protagonistId)
}

private val branchJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

/** 一次合并（结算式融入）的记账。 */
@Serializable
data class WxBranchMergeRecord(
    val atMillis: Long = 0L,
    val fromFloor: Int = 0,
    val toFloor: Int = 0,
    val mainFloorId: String = "",
    val summaryText: String = "",
)

/**
 * 分支会话元数据（落 header `chat_metadata["tellev_branch"]`）。
 *
 * [protagonistName] / [profileSnapshot] / [chatsSnapshot] / [chatsTitle] 是创建时冻结的材料快照
 * （A 全景快照口径：之后联系人或微信聊天记录变化都不影响该分支）；前缀边界由
 * [anchorIndex] 推导，不逐楼打私有标记。
 */
@Serializable
data class WxBranchMeta(
    val baseSessionId: String = "",
    val anchorIndex: Int = 0,
    val baseAnchorFloorId: String = "",
    val protagonistKind: String = WX_BRANCH_PROTAGONIST_CONTACT,
    val protagonistId: String = "",
    val createdAtMillis: Long = 0L,
    /** 已合并到分支第几楼（分支 messages 下标）；-1 = 未合并。 */
    val mergedUpToFloor: Int = -1,
    val mergeHistory: List<WxBranchMergeRecord> = emptyList(),
    /** 挂靠对象名（快照；联系人被删后列表仍显示）。 */
    val protagonistName: String = "",
    /** 档案快照渲染文本（联系人授权口径：含隐藏层、不带「仅你知道」）。 */
    val profileSnapshot: String = "",
    /** 微信聊天记录快照正文（formatHistory 渲染）；空 = 无记录 / 没带。 */
    val chatsSnapshot: String = "",
    /** 聊天记录块标题（含天数）。 */
    val chatsTitle: String = "",
    /**
     * 「分支进行中」横幅已被用户点 × 关闭（2026-12-28，记住关闭）：正文页与微信窗口共用
     * 这一份——关的是这条分支的横幅，别的分支（新建 = 新记录）照常挂出；⋯ 菜单里的
     * 「分支进行中」状态文案不受影响，随时能回到分支列表。
     */
    val bannerDismissed: Boolean = false,
    /**
     * 分支被用户主动结束的时刻（2026-12-29；0 = 进行中）。结束后分支只读：不能聊天、
     * 生成、总结、撤销、编辑删除；主角的微信聊天对主线恢复可见（不再下发静音）。
     */
    val endedAtMillis: Long = 0L,
)

/** 前缀快照过滤选项：默认全量 0..锚点；可选「按剧情上下文设置」过滤。 */
data class BranchPrefixOptions(
    val useStoryFilter: Boolean = false,
    val storyFloors: Int = 10,
    val storyFilter: String = WX_STORY_FILTER_ALL,
    val storyFilterTags: String = "",
)

fun newBranchId(): String = "branch-${UUID.randomUUID()}"

fun isWechatBranchMetadata(metadata: JsonObject): Boolean =
    (metadata[TELLEV_ORIGIN_KEY] as? JsonPrimitive)?.contentOrNull == TELLEV_ORIGIN_WECHAT_BRANCH

fun ChatSession.isWechatBranch(): Boolean = isWechatBranchMetadata(metadata)

fun encodeBranchMeta(meta: WxBranchMeta): JsonObject =
    branchJson.encodeToJsonElement(meta).jsonObject

fun decodeBranchMeta(obj: JsonObject?): WxBranchMeta? =
    obj?.let { runCatching { branchJson.decodeFromJsonElement(WxBranchMeta.serializer(), it) }.getOrNull() }

fun ChatSession.wechatBranchMeta(): WxBranchMeta? =
    decodeBranchMeta(metadata[TELLEV_BRANCH_META_KEY] as? JsonObject)

/** 第 [index] 楼是否属于前缀快照（只读）。 */
fun ChatSession.isBranchPrefixFloor(index: Int): Boolean {
    if (!isWechatBranch()) return false
    val meta = wechatBranchMeta() ?: return false
    return index <= meta.anchorIndex
}

/** 分支状态投影（正文横幅 / 微信聊天菜单状态用）：读侧、纯派生。 */
data class WxBranchStatus(
    val branchId: String,
    val protagonistKind: String,
    val protagonistId: String,
    val name: String,
    val createdAtMillis: Long,
    val mergedUpToFloor: Int,
    /** 还没合并回正文的自生楼层数（> 0 才有可融入内容）。 */
    val unmergedFloors: Int,
    /**
     * 分支还没合并完（含刚创建、还没生成楼层的空分支）：未合并期间该主角的聊天在正文
     * 注入里静音，也是正文横幅 / 微信菜单状态的依据。
     */
    val unmerged: Boolean,
    /** 该分支的「进行中」横幅被用户关掉（WxBranchMeta.bannerDismissed 投影，2026-12-28）。 */
    val bannerDismissed: Boolean = false,
    /** 分支已被用户主动结束（只读；WxBranchMeta.endedAtMillis 投影，2026-12-29）。 */
    val ended: Boolean = false,
)

/** 分支已全部并入主线（有合并记录且合并进度盖到分支最后一楼）。 */
private fun WxBranchMeta.fullyMerged(lastFloorIndex: Int): Boolean =
    mergeHistory.isNotEmpty() && mergedUpToFloor >= lastFloorIndex

fun ChatSession.wechatBranchStatus(): WxBranchStatus? {
    val meta = wechatBranchMeta() ?: return null
    val from = WechatStoryBranchSummary.nextMergeFrom(meta)
    val unmergedFloors = (messages.lastIndex - from + 1).coerceAtLeast(0)
    return WxBranchStatus(
        branchId = id,
        protagonistKind = meta.protagonistKind,
        protagonistId = meta.protagonistId,
        name = meta.protagonistName.ifBlank { meta.protagonistId },
        createdAtMillis = meta.createdAtMillis,
        mergedUpToFloor = meta.mergedUpToFloor,
        unmergedFloors = unmergedFloors,
        unmerged = !meta.fullyMerged(messages.lastIndex),
        bannerDismissed = meta.bannerDismissed,
        ended = meta.endedAtMillis > 0,
    )
}

/** 该分支是否还在静音主角的微信聊天（进行中 = 未结束且还有未合并楼层）。 */
fun ChatSession.branchStoryMuted(): Boolean {
    val meta = wechatBranchMeta() ?: return false
    return meta.endedAtMillis == 0L && !meta.fullyMerged(messages.lastIndex)
}

/**
 * 分支静音的起点（2026-12-29 修正）：最后一次并入正线的分支楼层时刻——已总结给主线听过
 * 的时间段保持可见，只有「最后总结点之后」的聊天被藏；从未并入过才回落创建时刻。
 */
fun ChatSession.branchMuteCutoffMillis(meta: WxBranchMeta): Long =
    messages.getOrNull(meta.mergedUpToFloor)
        ?.createdAtMillis
        ?.takeIf { meta.mergedUpToFloor >= 0 && it > 0 }
        ?: meta.createdAtMillis

/**
 * 把某条分支的「进行中」横幅关掉（2026-12-28：点 × 记住关闭，落盘进分支元数据）。
 * 只改 [WxBranchMeta.bannerDismissed]，分支楼层与合并进度不动；调用方负责推进
 * `wechatBranchRevision` 让两处横幅（正文页 / 微信窗口）重查。
 */
suspend fun dismissWechatBranchBanner(dataStore: StDataStore, branchId: String): Boolean {
    val session = dataStore.readChatSession(branchId) ?: return false
    val meta = session.wechatBranchMeta() ?: return false
    if (meta.bannerDismissed) return true
    val updated = session.copy(
        metadata = JsonObject(
            session.metadata + (TELLEV_BRANCH_META_KEY to encodeBranchMeta(meta.copy(bannerDismissed = true))),
        ),
    )
    dataStore.saveChatSession(updated)
    return true
}

/** 分支里可供总结/合并的楼层范围：锚点之后的自生楼层。 */
fun ChatSession.branchFloorsAfterAnchor(): List<ChatMessage> {
    val meta = wechatBranchMeta() ?: return emptyList()
    return messages.drop((meta.anchorIndex + 1).coerceAtLeast(0))
}

/**
 * 已创建过分支的「(主角类型, 主角 id)」集合（2026-12-28，不论合并状态）——聊天窗口提醒条、
 * 附近卡片 / 活动卡的「分支」按钮等创建入口的显隐依据：同一个主角已有过分支就不再重复
 * 引导（想再开走 ⋯ 菜单）。[branches] 传 `dataStore.listWechatBranchSessions(baseSessionId)`。
 */
fun branchProtagonistTargets(branches: List<ChatSession>): Set<Pair<String, String>> =
    branches.mapNotNull { session ->
        session.wechatBranchMeta()?.let { it.protagonistKind to it.protagonistId }
    }.toSet()

/** 选取前缀快照：全量 0..anchor 或按剧情上下文设置过滤（最近 N 层 + 标签保留/剔除）。 */
fun selectBranchPrefix(
    baseMessages: List<ChatMessage>,
    anchorIndex: Int,
    options: BranchPrefixOptions = BranchPrefixOptions(),
): List<ChatMessage> {
    if (baseMessages.isEmpty() || anchorIndex < 0) return emptyList()
    val clamped = anchorIndex.coerceIn(0, baseMessages.lastIndex)
    val source = baseMessages.subList(0, clamped + 1)
    if (!options.useStoryFilter) return source.toList()
    val floors = source.filter { it.role != MessageRole.System && it.content.isNotBlank() }
    val limited = floors.takeLast(options.storyFloors.coerceIn(0, 50))
    val tags = WechatPromptKit.parseStoryFilterTags(options.storyFilterTags)
    return limited.mapNotNull { msg ->
        val stripped = WechatReplyParser.stripWechat(msg.content)
        val kept = WechatPromptKit.filterStoryFloor(stripped, options.storyFilter, tags).trim()
        if (kept.isEmpty()) {
            null
        } else {
            msg.copy(
                content = kept,
                swipes = if (msg.swipes.isEmpty()) emptyList() else listOf(kept),
                swipeIndex = 0,
            )
        }
    }
}

/** 挂靠对象显示名（联系人 / 附近的人 / 群聊；转正者按联系人读）。 */
fun branchProtagonistName(data: WechatData, kind: String, id: String): String = when (kind) {
    WX_BRANCH_PROTAGONIST_GROUP ->
        data.chat(id)?.takeIf { it.type == WX_CHAT_GROUP }?.groupName?.ifBlank { id } ?: id
    WX_BRANCH_PROTAGONIST_NEARBY -> {
        val person = data.nearbyPeople.firstOrNull { it.id == id }
        val linkedContact = person?.promotedContactId?.let { data.contact(it) }
        linkedContact?.displayName() ?: person?.name.orEmpty().ifBlank { id }
    }
    else -> data.contact(id)?.displayName()?.ifBlank { id } ?: id
}

/** 按 protagonistId 取「那一个」微信会话（联系人主会话 / 陌生人临时会话 / 群聊；转正后回查 mainChats）。 */
fun branchChatForProtagonist(data: WechatData, kind: String, id: String): WxChat? {
    if (kind == WX_BRANCH_PROTAGONIST_GROUP) {
        return data.chats.firstOrNull { it.type == WX_CHAT_GROUP && it.id == id }
    }
    val main = data.mainChats.firstOrNull { it.type == WX_CHAT_SINGLE && it.contactId == id }
    return if (kind == WX_BRANCH_PROTAGONIST_NEARBY) {
        NearbyChatStore.chat(data, id) ?: main
    } else {
        main ?: NearbyChatStore.chat(data, id)
    }
}

/**
 * 档案快照（客人授权口径，按联系人规则）：返回 (显示名, 渲染文本)。
 * 联系人优先 linkedNearbyPerson 的完整档案；陌生人取本人档案；群聊 = 群名 + 活动信息（若有）
 * + 成员名单与档案；都空返回 ""。
 */
fun renderBranchProfileSnapshot(data: WechatData, kind: String, id: String): Pair<String, String> {
    val name = branchProtagonistName(data, kind, id)
    if (kind == WX_BRANCH_PROTAGONIST_GROUP) {
        val chat = branchChatForProtagonist(data, kind, id) ?: return name to ""
        val text = buildString {
            val activityInfo = WechatActivityOps.activityInfoText(data, chat.id, data.nowMillis)
            if (activityInfo.isNotBlank()) {
                append(activityInfo).append("\n\n")
            }
            val members = WechatPromptKit.chatMembers(chat)
                .mapNotNull { data.groupMember(it) }
                .filter { !it.blocked }
            if (members.isNotEmpty()) {
                append("群成员：\n")
                append(members.joinToString("\n") { contact ->
                    val line = WechatGreetingOps.contactPromptLine(data, contact)
                    if (line != null) {
                        "- " + contactPromptName(contact) + line
                    } else {
                        buildString {
                            append("- ").append(contactPromptName(contact))
                            if (contact.gender != WX_GENDER_UNKNOWN) {
                                append("，性别：").append(if (contact.gender == WX_GENDER_MALE) "男" else "女")
                            }
                            val relation = WechatGreetingOps.contactRelationText(data, contact)
                            if (relation.isNotBlank()) append("，关系：").append(relation)
                            val persona = WechatGreetingOps.contactPersonaText(data, contact)
                            if (persona.isNotBlank()) append("，人设：").append(persona)
                        }
                    }
                })
            }
        }
        return name to text.trim()
    }
    val text = if (kind == WX_BRANCH_PROTAGONIST_NEARBY) {
        val person = data.nearbyPeople.firstOrNull { it.id == id }
        val linkedContact = person?.promotedContactId?.let { data.contact(it) }
        when {
            linkedContact != null -> WechatGreetingOps.contactPersonaText(data, linkedContact)
            person != null -> WechatGreetingOps.contactPersonaText(person)
            else -> ""
        }
    } else {
        data.contact(id)?.let { WechatGreetingOps.contactPersonaText(data, it) }
            ?: data.nearbyPeople.firstOrNull { it.id == id }?.let { WechatGreetingOps.contactPersonaText(it) }
            ?: ""
    }
    return name to text.trim()
}

/**
 * 该角色微信聊天记录快照：直接按 protagonistId 取那一个会话（不复用 moduleChatsText，它排除
 * 临时会话），按 `chatDays`（微信时钟 nowMillis）+ `chatLimit` 截取并冻结。
 */
fun branchRecentChatMessages(
    data: WechatData,
    chat: WxChat?,
    cfg: WxModuleContextSettings,
): List<WxMessage> {
    if (!cfg.chats || chat == null) return emptyList()
    val days = cfg.chatDays
    val floor = if (days < 0 || !wxTimeKnown(data.nowMillis)) Long.MIN_VALUE
        else data.nowMillis - days.toLong() * 86_400_000L
    return chat.messages
        .filter { it.createdAtMillis >= floor }
        .takeLast(cfg.chatLimit.coerceAtLeast(1))
}

fun branchChatsSnapshot(
    data: WechatData,
    settings: WechatSettings,
    chat: WxChat?,
    protagonistName: String,
    cfg: WxModuleContextSettings = settings.branchContext,
): Pair<String, String> {
    if (!cfg.chats || chat == null) return "" to ""
    val days = cfg.chatDays
    val recent = branchRecentChatMessages(data, chat, cfg)
    if (recent.isEmpty()) return "" to ""
    val isGroup = chat.type == WX_CHAT_GROUP
    val mediaTier = settings.slotTier(if (isGroup) WechatPromptSlot.GROUP else WechatPromptSlot.SINGLE)
    val body = WechatPromptKit.formatHistory(
        data = data,
        chat = chat.copy(messages = recent),
        limit = recent.size,
        mediaTier = mediaTier,
        peerName = protagonistName,
    )
    // 群聊分支额外带「群成员与用户的私聊记录」（2026-12-26，与正式群聊窗口同款）：成员们各自
    // 跟用户的私聊是群分支的重要背景；参数复用正式群聊设置（条数 / 天数 / 小时），开关同
    // 聊天记录总开关——关了聊天记录 = 群本体和成员私聊一起不带（同正式窗口 actCfg.chats 口径）。
    val memberPrivate = if (isGroup) {
        WechatPromptKit.groupMemberPrivateHistoryText(
            data, chat,
            settings.groupMemberPrivateLimit,
            mediaTier = mediaTier,
            days = settings.groupMemberPrivateDays,
            hours = settings.groupMemberPrivateHours,
        )
    } else {
        ""
    }
    val full = listOf(body, memberPrivate).filter { it.isNotBlank() }.joinToString("\n\n")
    if (full.isBlank()) return "" to ""
    val title = if (isGroup) {
        if (days < 0) "【群聊「$protagonistName」的微信聊天记录】"
        else "【群聊「$protagonistName」的微信聊天记录 · 最近 $days 天】"
    } else {
        if (days < 0) "【与 $protagonistName 的微信聊天记录】"
        else "【与 $protagonistName 的微信聊天记录 · 最近 $days 天】"
    }
    return title to full
}

/** 创建分支会话（纯构造）：复制 header/metadata + 前缀快照；不逐楼打私有标记。 */
fun buildWechatBranchSession(
    base: ChatSession,
    branchId: String,
    prefix: List<ChatMessage>,
    meta: WxBranchMeta,
): ChatSession {
    val metadata = JsonObject(
        base.metadata + mapOf(
            TELLEV_ORIGIN_KEY to JsonPrimitive(TELLEV_ORIGIN_WECHAT_BRANCH),
            TELLEV_BRANCH_META_KEY to encodeBranchMeta(meta),
        ),
    )
    return base.copy(
        id = branchId,
        title = base.title,
        messages = prefix,
        metadata = metadata,
        rawHeader = base.rawHeader,
        storageRevision = 0,
    )
}

/** 分支请求级临时条目（恒激活、不吃预算，仿 WechatModuleHooks.storyArchiveEntries）。 */
fun branchTempWorldEntries(branchId: String, meta: WxBranchMeta): List<WorldBookEntry> = buildList {
    val name = meta.protagonistName.ifBlank { meta.protagonistId }
    val isGroup = meta.protagonistKind == WX_BRANCH_PROTAGONIST_GROUP
    val profileHeader = if (isGroup) "群聊档案" else "角色档案"
    // 分支语境（2026-12-27）：模型之前只看到「角色档案 + 聊天记录」两段材料，不知道这是
    // 一段从主线岔出的分支、也不知道该围绕谁推进。这第一段把定位说清楚——围绕主角 / 群聊
    // 的当前剧情展开，不把手机里其他联系人、全局朋友圈当成主线；目的让模型从聊天内容自行
    // 读，不额外让用户填。
    val anchorText = if (meta.anchorIndex >= 0) "从主线第 ${meta.anchorIndex + 1} 楼岔出" else "从主线岔出"
    val focus = if (isGroup) {
        "群聊「$name」里的人和这场群聊的来龙去脉"
    } else {
        "角色「$name」"
    }
    add(
        WorldBookEntry(
            id = "wx-branch-context-$branchId",
            keys = listOf(name).filter { it.isNotBlank() },
            content = "【剧情分支语境】这是${anchorText}的一段分支剧情，不是主线正在发生的事。本段主要围绕$focus" +
                "展开：跟着下面的档案与聊天记录推进当前剧情，人物的动机与目标从这些内容里读；" +
                "不要把手机里其他联系人、全局朋友圈或其他会话当成这条分支的主线，也不要把分支之外的人强行拉进来。",
            constant = true,
            position = WorldInfoPosition.AFTER.value,
            insertionOrder = BRANCH_CONTEXT_ORDER,
            ignoreBudget = true,
            comment = "剧情分支·语境",
        ),
    )
    if (meta.profileSnapshot.isNotBlank()) {
        add(
            WorldBookEntry(
                id = "wx-branch-profile-$branchId",
                keys = listOf(name).filter { it.isNotBlank() },
                content = "【$profileHeader · $name】\n${meta.profileSnapshot}",
                constant = true,
                position = WorldInfoPosition.AFTER.value,
                insertionOrder = BRANCH_MATERIAL_ORDER,
                ignoreBudget = true,
                comment = "剧情分支·$profileHeader（$name）",
            ),
        )
    }
    if (meta.chatsSnapshot.isNotBlank()) {
        val title = meta.chatsTitle.ifBlank { "【与 $name 的微信聊天记录】" }
        add(
            WorldBookEntry(
                id = "wx-branch-chats-$branchId",
                keys = listOf(name).filter { it.isNotBlank() },
                content = "$title\n${meta.chatsSnapshot}",
                constant = true,
                position = WorldInfoPosition.AFTER.value,
                insertionOrder = BRANCH_MATERIAL_ORDER,
                ignoreBudget = true,
                comment = "剧情分支·微信聊天记录（$name）",
            ),
        )
    }
}

private const val BRANCH_MATERIAL_ORDER = 100_000

/** 分支语境段排在档案 / 聊天记录之前（insertionOrder 越小越靠前）。 */
private const val BRANCH_CONTEXT_ORDER = BRANCH_MATERIAL_ORDER - 1

/** 写盘创建分支：选前缀 → 冻结档案/聊天记录快照 → 保存并重读。 */
suspend fun createWechatBranch(
    dataStore: StDataStore,
    data: WechatData,
    settings: WechatSettings,
    base: ChatSession,
    anchorIndex: Int,
    protagonistKind: String,
    protagonistId: String,
    prefixOptions: BranchPrefixOptions = BranchPrefixOptions(),
    createdAtMillis: Long = data.nowMillis,
): ChatSession {
    val prefix = selectBranchPrefix(base.messages, anchorIndex, prefixOptions)
    val clampedBaseAnchor = if (base.messages.isEmpty()) -1 else anchorIndex.coerceIn(0, base.messages.lastIndex)
    val anchorFloorId = base.messages.getOrNull(clampedBaseAnchor)?.id.orEmpty()
    val (name, profile) = renderBranchProfileSnapshot(data, protagonistKind, protagonistId)
    val chat = branchChatForProtagonist(data, protagonistKind, protagonistId)
    val (chatsTitle, chats) = branchChatsSnapshot(data, settings, chat, name)
    val meta = WxBranchMeta(
        baseSessionId = base.id,
        anchorIndex = prefix.lastIndex,
        baseAnchorFloorId = anchorFloorId,
        protagonistKind = protagonistKind,
        protagonistId = protagonistId,
        createdAtMillis = createdAtMillis,
        mergedUpToFloor = -1,
        mergeHistory = emptyList(),
        protagonistName = name,
        profileSnapshot = profile,
        chatsSnapshot = chats,
        chatsTitle = chatsTitle,
    )
    val branch = buildWechatBranchSession(base, newBranchId(), prefix, meta)
    dataStore.saveChatSession(branch)
    return dataStore.readChatSession(branch.id)
}