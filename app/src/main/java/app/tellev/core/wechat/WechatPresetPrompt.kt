package app.tellev.core.wechat

import app.tellev.core.model.CharacterCard
import app.tellev.core.model.ChatMessage
import app.tellev.core.model.GenerationPreset
import app.tellev.core.model.MessageRole
import app.tellev.core.model.Persona
import app.tellev.core.prompt.PromptMessage
import app.tellev.core.wechat.WechatCallPrompt.CALL_ACT_NOTE
import app.tellev.core.wechat.WechatCallPrompt.CALL_XRAY_RULE
import app.tellev.core.wechat.WechatCallPrompt.TOPIC_CARDS_RULE
import app.tellev.core.wechat.WechatCallPrompt.chatCallReminder
import app.tellev.core.wechat.WechatPromptHistory.HISTORY_FULL_MEDIA_COUNT
import app.tellev.core.wechat.WechatPromptHistory.formatHistory
import app.tellev.core.wechat.WechatPromptHistory.groupMemberPrivateHistoryText
import app.tellev.core.wechat.WechatPromptHistory.peerGroupHistoryText
import app.tellev.core.wechat.WechatPromptKit.PresetPromptEntry
import app.tellev.core.wechat.WechatPromptKit.expandMacros
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

internal object WechatPresetPrompt {
    // ----------------------------------------------------------------------
    // 预设模式（presetMode）的请求合成，见 docs/WECHAT_PRESET_MODE_DESIGN.md：
    // 微信材料合成进正文同款 PromptBuildRequest，由 DefaultPromptEngine 渲染预设条目。
    // ----------------------------------------------------------------------

    /**
     * 预设模式的优先级声明，随格式尾注一起垫底：预设里强势的输出条目可能与微信格式
     * 冲突，模型动笔前读到的最后一句以此为准。
     */
    private const val PRESET_MODE_PRIORITY =
        "输出格式以上面的微信格式规范为准：回复先输出 <CurrentDateTime>yyyy-MM-dd HH:mm</CurrentDateTime> 时间标签" +
            "（预设要求先思考的，思考块放在时间标签之前），然后是 <wechat …> 块，以单独一行 </wechat> 结束；" +
            "预设要求的外层包裹标签（如 <game>…</game>）可以保留，里面必须是时间标签和完整的 <wechat> 块；" +
            "预设里与它冲突的输出要求（小说体、正文排版、结尾方式、替用户收尾总结）一律忽略。"

    /**
     * 预设模式的历史楼层：把窗口消息切成轮——连续的「我」消息合成一个 user 楼层（行格式与
     * 【聊天记录】一致），连续的对方消息合成一个 assistant 楼层，内容是当年回复的原样形状
     * （时间标签 + <wechat> 块 + 短时间戳行 + 收尾），让预设的 depth 注入相对真实的历史楼层
     * 落位，模型读到「自己之前就这么回的」。[chat] 的消息应事先剔除待回复的最新消息并按
     * [maxMessages] 截尾（与旧路径的 historyMessageLimit 同口径）。
     */
    fun presetModeFloors(
        data: WechatData,
        chat: WxChat,
        maxMessages: Int,
        mediaTier: String? = null,
        mediaFullCount: Int = HISTORY_FULL_MEDIA_COUNT,
    ): List<ChatMessage> {
        val messages = chat.messages.takeLast(maxMessages.coerceAtLeast(1))
        if (messages.isEmpty()) return emptyList()
        val myName = data.userInfo.nickname.ifBlank { "User" }
        val chatName = data.chatPromptName(chat)
        val chatType = if (chat.type == WX_CHAT_GROUP) "群聊" else "私聊"
        val out = mutableListOf<ChatMessage>()
        var i = 0
        while (i < messages.size) {
            val mine = messages[i].senderId == WX_ME
            var j = i + 1
            while (j < messages.size && (messages[j].senderId == WX_ME) == mine) j++
            val run = messages.subList(i, j)
            val last = run.last()
            val stamp = if (last.createdAtMillis > 0L) {
                "<CurrentDateTime>" +
                    SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(last.createdAtMillis)) +
                    "</CurrentDateTime>"
            } else {
                ""
            }
            val dateAttr = if (last.createdAtMillis > 0L) {
                SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date(last.createdAtMillis))
            } else {
                ""
            }
            out += if (mine) {
                ChatMessage(
                    id = "wxp-u-$i",
                    role = MessageRole.User,
                    name = myName,
                    content = formatHistory(data, chat.copy(messages = run), run.size, mediaTier, mediaFullCount = mediaFullCount),
                    createdAtMillis = last.createdAtMillis,
                )
            } else {
                val body = formatHistory(
                    data, chat.copy(messages = run), run.size, mediaTier,
                    shortTime = true, mediaFullCount = mediaFullCount,
                )
                val lines = listOf(stamp, """<wechat date="$dateAttr" chatType="$chatType" chatName="$chatName">""", body, "</wechat>")
                ChatMessage(
                    id = "wxp-a-$i",
                    role = MessageRole.Assistant,
                    name = chatName,
                    content = lines.filter { it.isNotBlank() }.joinToString("\n"),
                    createdAtMillis = last.createdAtMillis,
                )
            }
            i = j
        }
        return out
    }

    /**
     * 预设模式的历史头部楼层（调用方垫在第一条历史楼层之前，floors 为空时不插）：
     *  - 背景块楼层（有内容才有）：私聊窗口的「TA 参加的群聊记录」
     *    （[peerGroupHistoryText]）、群聊窗口的「群成员与用户的私聊记录」
     *    （[groupMemberPrivateHistoryText]）——它们是背景材料，不是聊天记录本体；
     *  - 说明行楼层（始终有）：标注下面这个节点开始是微信聊天记录、方向从旧到新、
     *    每行怎么读、<wechat> 块是当时回复的原样。背景材料和「历史从这开始」的标注
     *    分开各占一个节点，历史开头有明确的边界。
     */
    fun presetModeHeaderFloors(
        data: WechatData,
        chat: WxChat,
        peerGroupText: String,
        memberPrivateText: String = "",
    ): List<ChatMessage> {
        val out = mutableListOf<ChatMessage>()
        val background = listOf(peerGroupText, memberPrivateText).filter { it.isNotBlank() }.joinToString("\n\n")
        if (background.isNotBlank()) {
            out += ChatMessage(id = "wxp-bg", role = MessageRole.System, name = "", content = background, createdAtMillis = 0L)
        }
        val chatName = data.chatPromptName(chat)
        val label = buildString {
            append(
                if (chat.type == WX_CHAT_GROUP) {
                    "【聊天记录】以下是微信群聊「$chatName」的聊天记录，按时间从旧到新；"
                } else {
                    "【聊天记录】以下是「$chatName」与${data.userInfo.nickname.ifBlank { "用户" }}的微信私聊记录，按时间从旧到新；"
                },
            )
            append("每行格式为 [HH:mm] [消息类型]发送人: 内容，其中 <wechat> 块是你当时回复的原样。")
        }
        out += ChatMessage(id = "wxp-head", role = MessageRole.System, name = "", content = label, createdAtMillis = 0L)
        return out
    }

    /** 预设模式的合成卡：卡名由调用方解析（联系人挂卡名 → 正文卡名 → 窗口名），人设进 description，剧情背景进 scenario。 */
    fun presetModeCharacter(name: String, personaText: String, scenario: String): CharacterCard = CharacterCard(
        id = "wechat-preset-mode",
        name = name.ifBlank { "Assistant" },
        description = personaText,
        scenario = scenario,
    )

    /** 预设模式的合成 persona：`{{user}}`/`{{persona}}` 的来源，即「我」页这份微信自己的身份。 */
    fun presetModePersona(nickname: String, description: String): Persona = Persona(
        id = "wechat-preset-mode",
        name = nickname.ifBlank { "User" },
        description = description,
    )

    /**
     * 预设模式的通话回复尾注（[presetModeTail] 的通话变体）：规则槽文本照用，通话规则
     * 追加在格式尾注之后，优先级声明仍在最后压轴（外层包裹标签的兼容写法在这里，别丢）。
     * [topicCards] = 话题卡开着（追加话题卡规则，与 CALL 槽位并列）；[hasActHistory] =
     * 历史里有动作消息（追加动作说明）；[xrayOn] = 透视开关开着（常开）
     * ——全部是代码侧常量，不进槽位。
     */
    fun presetModeCallTail(
        settings: WechatSettings,
        chat: WxChat,
        vars: Map<String, String>,
        worldBookImageRules: Boolean = false,
        /** 通话回复重试时的纠正说明：插在通话规则之后、优先级声明之前。 */
        retryNote: String = "",
        topicCards: Boolean = false,
        hasActHistory: Boolean = false,
        xrayOn: Boolean = false,
    ): String =
        expandMacros(
            settings.promptText(
                if (chat.type == WX_CHAT_GROUP) WechatPromptSlot.GROUP else WechatPromptSlot.SINGLE,
                worldBookImageRules,
            ),
            vars,
        ) + "\n\n" + chatCallReminder(settings, vars) +
            (if (hasActHistory) "\n\n" + expandMacros(CALL_ACT_NOTE, vars) else "") +
            (if (topicCards) "\n\n" + expandMacros(TOPIC_CARDS_RULE, vars) else "") +
            (if (xrayOn) "\n\n" + expandMacros(CALL_XRAY_RULE, vars) else "") +
            (if (retryNote.isBlank()) "" else "\n\n" + retryNote) +
            "\n\n" + PRESET_MODE_PRIORITY

    /**
     * 预设模式的格式尾注：单聊 / 群聊规则槽文本（用户预设照用，宏照展开）+ 优先级声明。
     * 调用方把它作为请求最后一条 system——预设带 assistant 预填时插在预填之前。
     */
    fun presetModeTail(
        settings: WechatSettings,
        chat: WxChat,
        vars: Map<String, String>,
        worldBookImageRules: Boolean = false,
        callHistoryNote: String = "",
    ): String =
        expandMacros(
            settings.promptText(
                if (chat.type == WX_CHAT_GROUP) WechatPromptSlot.GROUP else WechatPromptSlot.SINGLE,
                worldBookImageRules,
            ),
            vars,
        ) + "\n\n" +
            (if (callHistoryNote.isBlank()) "" else callHistoryNote + "\n\n") +
            PRESET_MODE_PRIORITY

    /**
     * 预设模式 AI 代发的尾注：代发规则槽文本（用户预设照用，宏照展开）+ 代发优先级声明
     * （压住预设的回复格式条目：代发只写「我」的消息行，不写时间标签与 <wechat> 块）+
     * 零钱（红包 / 转账规则引用它；旧路径在【基本信息】里带，这里跟在声明里）。
     */
    fun presetModeProxyTail(
        settings: WechatSettings,
        chat: WxChat,
        vars: Map<String, String>,
        balance: String,
    ): String =
        expandMacros(settings.promptText(WechatPromptSlot.PROXY_SEND), vars) + "\n\n" +
            "输出格式以上面的代发规则为准：只输出「[消息类型]我: 内容」的消息行，不写 <CurrentDateTime> " +
            "时间标签、不写 <wechat> 块、不替对方写消息；预设要求先思考的，思考块放在消息行之前；" +
            "预设里与代发规则冲突的输出要求（回复格式、正文包裹、选项、变量更新等）一律忽略。" +
            "当前零钱：$balance。"

    /**
     * 尾注落位：追加到 [messages] 末尾；末尾本来就是 assistant（预设的 assistant_prefill）
     * 时插在它前面，保持预填压轴。
     */
    fun withPresetModeTail(messages: List<PromptMessage>, tail: String): List<PromptMessage> {
        val out = messages.toMutableList()
        val insertAt = if (out.lastOrNull()?.role == MessageRole.Assistant) out.size - 1 else out.size
        out.add(insertAt, PromptMessage(role = MessageRole.System, content = tail))
        return out
    }

    /**
     * 预设模式的预设原文 → GenerationPreset：请求时现解析（原文存设置里，不进正文预设库、
     * 不动正文选择）。坏 JSON / 没导入返回 null，调用方报「预设读不出」。
     */
    fun parseImportedPreset(presetName: String, presetJson: String, providerType: String): GenerationPreset? {
        val text = presetJson.trim()
        if (text.isEmpty()) return null
        return runCatching {
            app.tellev.core.storage.codec.PresetCodec.parsePreset(
                java.nio.file.Paths.get(presetName.ifBlank { "wechat-import" }),
                presetJsonFormat.parseToJsonElement(text).jsonObject,
                app.tellev.core.model.PresetCategory.OpenAi,
                providerType,
            )
        }.getOrNull()
    }

    private val presetJsonFormat = Json { ignoreUnknownKeys = true }

    /**
     * 预设副本里参与请求组装的条目（按 prompt_order 顺序，含停用的）。未排进
     * prompt_order 的（prompts_unused）引擎不会用到，不列。
     */
    fun presetPromptEntries(presetJsonText: String): List<PresetPromptEntry> {
        val text = presetJsonText.trim()
        if (text.isEmpty()) return emptyList()
        val preset = runCatching {
            app.tellev.core.storage.codec.PresetCodec.parsePreset(
                java.nio.file.Paths.get("wechat-preset"),
                presetJsonFormat.parseToJsonElement(text).jsonObject,
                app.tellev.core.model.PresetCategory.OpenAi,
                "",
            )
        }.getOrNull() ?: return emptyList()
        return preset.prompts.map {
            PresetPromptEntry(it.identifier, it.name.ifBlank { it.identifier }, it.enabled)
        }
    }

    /**
     * 切换预设副本里一个条目的启用开关，返回改写后的 JSON 文本；坏 JSON / 找不到条目返回
     * null。只改 prompts[].enabled 与引擎实际读取的 prompt_order 分组里对应项的 enabled
     * （与 PresetCodec.applyPromptOrder 同一选择规则：character_id 100001 组，没有则最后一组），
     * 其余字段原样保留。
     */
    fun togglePresetPrompt(presetJsonText: String, identifier: String, enabled: Boolean): String? {
        val root = runCatching {
            presetJsonFormat.parseToJsonElement(presetJsonText.trim())
        }.getOrNull() as? JsonObject ?: return null
        val prompts = root["prompts"] as? JsonArray ?: return null
        var found = false
        val updatedPrompts = JsonArray(prompts.map { element ->
            val obj = element as? JsonObject ?: return@map element
            if ((obj["identifier"] as? JsonPrimitive)?.content == identifier) {
                found = true
                JsonObject(obj.toMutableMap().apply { put("enabled", JsonPrimitive(enabled)) })
            } else element
        })
        if (!found) return null
        val merged = root.toMutableMap().apply { put("prompts", updatedPrompts) }
        val groups = root["prompt_order"] as? JsonArray
        if (groups != null) {
            val targetIndex = groups.indexOfFirst { group ->
                val obj = group as? JsonObject ?: return@indexOfFirst false
                (obj["character_id"] as? JsonPrimitive)?.content?.toIntOrNull() == 100001
            }.takeIf { it >= 0 } ?: groups.indexOfLast { it is JsonObject }
            if (targetIndex >= 0) {
                val group = groups[targetIndex] as JsonObject
                val order = group["order"] as? JsonArray
                if (order != null) {
                    val updatedOrder = JsonArray(order.map { element ->
                        val obj = element as? JsonObject ?: return@map element
                        if ((obj["identifier"] as? JsonPrimitive)?.content == identifier) {
                            JsonObject(obj.toMutableMap().apply { put("enabled", JsonPrimitive(enabled)) })
                        } else element
                    })
                    val updatedGroup = JsonObject(group.toMutableMap().apply { put("order", updatedOrder) })
                    merged["prompt_order"] = JsonArray(groups.mapIndexed { index, g ->
                        if (index == targetIndex) updatedGroup else g
                    })
                }
            }
        }
        return JsonObject(merged).toString()
    }

    /**
     * 重新选择同一个预设时保留微信侧已调好的条目开关：按 identifier 沿用 [oldJsonText]
     * 的 enabled 状态；新预设里没有的条目忽略，新出现的条目用新预设自带的状态。
     */
    fun carryOverPresetToggles(newJsonText: String, oldJsonText: String): String {
        val oldStates = presetPromptEntries(oldJsonText).associate { it.identifier to it.enabled }
        if (oldStates.isEmpty()) return newJsonText
        val newIds = presetPromptEntries(newJsonText).mapTo(mutableSetOf()) { it.identifier }
        var out = newJsonText
        for ((identifier, enabled) in oldStates) {
            if (identifier in newIds) out = togglePresetPrompt(out, identifier, enabled) ?: out
        }
        return out
    }
}
