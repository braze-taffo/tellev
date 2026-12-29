package app.tellev.core.wechat

import app.tellev.core.model.ChatMessage
import app.tellev.core.model.ChatSession
import app.tellev.core.model.MessageRole
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/** 分支总结结果（独立总结调用的输出契约：points + recap）。 */
data class WxBranchSummary(
    val points: List<String> = emptyList(),
    val recap: String = "",
)

/**
 * 结算式融入（docs/WECHAT_STORY_BRANCH_DESIGN.md §5）的纯逻辑：
 * 总结输入拼装与解析、旁白楼构造、mergeRecord 记账 / 撤销。全部纯函数，JVM 可测。
 * 真正的 AI 调用走 `WechatComms.runModuleTask(STORY_BRANCH_SUMMARY)`。
 */
object WechatStoryBranchSummary {

    /** 总结调用超出预算时最多带入的楼层文本字数（从最近楼层往前取，超出的整楼省略并注明前情）。 */
    const val MAX_FLOOR_CHARS = 12_000

    /** 总结调用的触发语。 */
    const val USER_TURN = "请按上面的要求总结这段剧情分支，只输出一个 JSON 对象，不要额外说明。"

    /** 固定输出契约（app 侧常量，不随槽位改动）。 */
    const val OUTPUT_CONTRACT: String = """【输出格式】只输出一个 JSON 对象，前后不要任何其他文字：
{"points": ["要点1", "要点2"], "recap": "回顾正文"}
- points：结构化要点数组（时间地点推进、发生的事件、关系/状态变化、承诺/物品/秘密、遗留线索）。
- recap：一段可直接写进主线正文的中文回顾正文（简练、第三人称叙述体；不带标题、不带 Markdown，写进主线后下一轮 AI 能读懂）。"""

    /** 「小总结」条目里成对标签的抓取（2026-12-29：分支回顾按预设格式落主线用）。 */
    private val PAIRED_TAG_REGEX = Regex("<([A-Za-z0-9_\\u4e00-\\u9fa5]{1,24})>[\\s\\S]*?</\\1>")

    /** 标签名看着像小总结的偏好词（命中即优先选它，不数出现次数）。 */
    private val SUMMARY_TAG_HINT = Regex("(?i)总结|summary|recap|plot|剧情")

    /**
     * 从导入预设 JSON 的开启条目里找「小总结」的包裹标签（2026-12-29）：条目正文含「小总结」
     * 字样时，抓其中成对的 `<标签>…</标签>`；有名字像总结类的标签优先选它，否则选出现最多
     * 的（并列取先出现）。找不到返回 null（回顾按普通旁白格式落主线）。
     */
    fun detectSummaryTag(presetJson: String): String? {
        val text = presetJson.trim()
        if (text.isEmpty()) return null
        val root = runCatching { Json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return null
        val prompts = root["prompts"] as? JsonArray ?: return null
        val counts = LinkedHashMap<String, Int>()
        for (element in prompts) {
            val obj = element as? JsonObject ?: continue
            if ((obj["enabled"] as? JsonPrimitive)?.booleanOrNull == false) continue
            val content = (obj["content"] as? JsonPrimitive)?.content ?: continue
            if (!content.contains("小总结")) continue
            PAIRED_TAG_REGEX.findAll(content).forEach { match ->
                val tag = match.groupValues[1]
                counts[tag] = (counts[tag] ?: 0) + 1
            }
        }
        if (counts.isEmpty()) return null
        return counts.entries.firstOrNull { SUMMARY_TAG_HINT.containsMatchIn(it.key) }?.key
            ?: counts.maxByOrNull { it.value }?.key
    }

    /** 下一次合并的默认起点：上次已合并的下一楼，且不低于锚点下一楼（总结输入不含前缀快照）。 */
    fun nextMergeFrom(meta: WxBranchMeta): Int = maxOf(meta.mergedUpToFloor + 1, meta.anchorIndex + 1)

    /** 分支里还有没有未合并的自生楼层。 */
    fun hasUnmergedFloors(session: ChatSession, meta: WxBranchMeta): Boolean {
        val from = nextMergeFrom(meta)
        return from <= session.messages.lastIndex
    }

    /** 拼一次总结调用（输入：该段分支楼层 + 简短人物/锚点背景；不含前缀快照）。 */
    fun buildSummaryPrompt(
        session: ChatSession,
        meta: WxBranchMeta,
        fromFloor: Int,
        toFloor: Int,
        slotText: String,
    ): WxModulePrompt {
        val firstAllowed = (meta.anchorIndex + 1).coerceAtLeast(0)
        val lastIndex = session.messages.lastIndex
        val from = fromFloor.coerceIn(firstAllowed, maxOf(firstAllowed, lastIndex))
        val to = toFloor.coerceIn(from, maxOf(from, lastIndex))
        val range = if (lastIndex >= 0 && from <= to && from <= lastIndex) {
            session.messages.subList(from, to.coerceAtMost(lastIndex) + 1)
        } else {
            emptyList()
        }

        // 超长时保留最近一段（从末尾往前装），省略的整楼在材料里注明。
        val kept = ArrayDeque<String>()
        var used = 0
        var omitted = 0
        for (index in range.indices.reversed()) {
            val msg = range[index]
            val body = msg.content.trim()
            if (body.isEmpty()) continue
            val role = when (msg.role) {
                MessageRole.User -> "我"
                MessageRole.System -> "旁白"
                else -> msg.name.ifBlank { "角色" }
            }
            val line = "【分支第 ${(from + index + 1)} 楼 · $role】\n$body"
            if (used + line.length > MAX_FLOOR_CHARS && kept.isNotEmpty()) {
                omitted = index + 1
                break
            }
            kept.addFirst(line)
            used += line.length
        }
        val floorsBlock = buildString {
            val name = meta.protagonistName.ifBlank { meta.protagonistId }
            if (omitted > 0) {
                append("（更早的 $omitted 楼因长度省略，下面只给出最近片段；回顾时请以这些楼层为准，开头可略带前情。）\n\n")
            }
            append(kept.joinToString("\n\n"))
        }.ifBlank { "（没有可总结的楼层内容）" }

        val anchor = session.messages.getOrNull(meta.anchorIndex)
        val timeTag = anchor?.let { floorTag(it.content, "CurrentDateTime") }.orEmpty()
        val location = anchor?.let { floorTag(it.content, "location") }.orEmpty()
        val background = buildString {
            append("【挂靠角色】").append(meta.protagonistName.ifBlank { meta.protagonistId })
            if (meta.profileSnapshot.isNotBlank()) {
                val brief = meta.profileSnapshot.take(600)
                append("\n【角色档案（节选）】").append(brief)
            }
            append("\n【锚点】分支从主线第 ").append(meta.anchorIndex + 2).append(" 楼岔开")
            if (timeTag.isNotBlank()) append("；锚点时间：").append(timeTag.trim())
            if (location.isNotBlank()) append("\n【锚点位置】").append(location.trim())
        }

        val head = wxModulePromptHead(WxModuleTaskKinds.STORY_BRANCH_SUMMARY)
        val materials = wxModuleMaterials(background, "【待总结的分支剧情楼层】\n$floorsBlock")
        val task = slotText.trim() + "\n\n" + OUTPUT_CONTRACT
        return WxModulePrompt(head = head, materials = materials, task = task)
    }

    /** 从楼层正文里抠最后一个 `<tag>…</tag>` 的包裹内容（没有返回空串）。 */
    private fun floorTag(content: String, tag: String): String {
        val regex = Regex("<$tag>([\\s\\S]*?)</$tag>")
        return regex.findAll(content).lastOrNull()?.groupValues?.getOrNull(1)?.trim().orEmpty()
    }

    /** 宽容解析总结输出：能给出一段非空 recap 就算成功。 */
    fun parseBranchSummary(reply: String): WxBranchSummary? {
        val obj = WechatNearbyGenerator.replyJsonObject(reply) ?: return null
        val points = obj.textList("points")
        val recap = obj.text("recap").ifBlank { obj.text("summary") }
            .ifBlank { obj.text("recapText") }.trim()
        if (recap.isBlank()) return null
        return WxBranchSummary(points = points, recap = recap)
    }

    /** 回复是不是一份可用的总结 JSON（runModuleTask 预设路径的 validate 用）。 */
    fun hasSummaryPayload(reply: String): Boolean = parseBranchSummary(reply) != null

    /**
     * 落入主线的旁白楼：role=System + metadata.type=narrator + 分支记账字段。
     * [summaryTag] 非空时（2026-12-29）：回顾正文用预设的「小总结」标签包裹——主线预设里
     * 「只认 n 楼内小总结」之类的正则能照常管理这条回顾；空 = 按普通旁白格式落。
     */
    fun buildNarratorMessage(
        branchId: String,
        protagonistName: String,
        fromFloor: Int,
        toFloor: Int,
        recap: String,
        messageId: String,
        createdAtMillis: Long,
        summaryTag: String? = null,
    ): ChatMessage {
        val title = "【分支剧情回顾 · ${protagonistName.ifBlank { branchId }}】"
        val body = recap.trim()
        val content = if (summaryTag.isNullOrBlank()) {
            "$title\n\n$body"
        } else {
            "$title\n\n<$summaryTag>$body</$summaryTag>"
        }
        val metadata = buildJsonObject {
            put("type", "narrator")
            put("tellev_branch_id", branchId)
            put("tellev_branch_from", fromFloor)
            put("tellev_branch_to", toFloor)
        }
        return ChatMessage(
            id = messageId,
            role = MessageRole.System,
            name = "System",
            content = content,
            createdAtMillis = createdAtMillis,
            metadata = metadata,
        )
    }

    /** 合并成功后更新分支记账：mergedUpToFloor 前进 + mergeHistory 追加一条。 */
    fun afterMerge(
        meta: WxBranchMeta,
        fromFloor: Int,
        toFloor: Int,
        mainFloorId: String,
        summaryText: String,
        atMillis: Long,
    ): WxBranchMeta = meta.copy(
        mergedUpToFloor = toFloor,
        mergeHistory = meta.mergeHistory + WxBranchMergeRecord(
            atMillis = atMillis,
            fromFloor = fromFloor,
            toFloor = toFloor,
            mainFloorId = mainFloorId,
            summaryText = summaryText,
        ),
    )

    /** 撤销最近一次合并后的记账：回退到上一条 mergeHistory 的终点（没有则 -1）。 */
    fun afterUndoLatestMerge(meta: WxBranchMeta): WxBranchMeta {
        if (meta.mergeHistory.isEmpty()) return meta
        val history = meta.mergeHistory.dropLast(1)
        return meta.copy(
            mergedUpToFloor = history.lastOrNull()?.toFloor ?: -1,
            mergeHistory = history,
        )
    }
}