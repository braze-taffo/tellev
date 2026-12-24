package app.tellev.feature.chat

import app.tellev.core.model.CharacterSummary
import java.text.Collator
import java.util.Locale

/**
 * 聊天页选角网格的排序规则。存储层只保存枚举名，此类型留在 UI 层。
 */
enum class ChatPickerSort {
    /** 导入时间 新→旧（文件最后修改时间倒序）。 */
    IMPORT_NEWEST,

    /** 导入时间 旧→新。 */
    IMPORT_OLDEST,

    /** 名称拼音正序。 */
    NAME_ASC,

    /** 名称拼音倒序。 */
    NAME_DESC,
}

/** 解析偏好里的排序枚举名；未知值回退到旧版默认（按名称正序）。 */
fun parseChatPickerSort(name: String?): ChatPickerSort =
    runCatching { ChatPickerSort.valueOf(name.orEmpty()) }.getOrDefault(ChatPickerSort.NAME_ASC)

/**
 * 选角页网格排序：置顶的卡永远排最前（置顶内部仍按所选规则排），其余卡按
 * [sort] 规则排。时间相同时按名称拼音兜底，保证顺序稳定。
 */
fun sortChatPickerCharacters(
    characters: List<CharacterSummary>,
    pinnedIds: Set<String>,
    sort: ChatPickerSort,
): List<CharacterSummary> {
    // Both the A–Z setting and the import-time tie breaker promise pinyin order.
    // The device locale may otherwise compare Chinese names by code point.
    val collator = Collator.getInstance(Locale.SIMPLIFIED_CHINESE)
    val nameTieBreak: Comparator<CharacterSummary> =
        Comparator { a, b -> collator.compare(a.name, b.name) }
    val rule = when (sort) {
        ChatPickerSort.IMPORT_NEWEST ->
            compareByDescending<CharacterSummary> { it.lastModifiedMillis }.then(nameTieBreak)
        ChatPickerSort.IMPORT_OLDEST ->
            compareBy<CharacterSummary> { it.lastModifiedMillis }.then(nameTieBreak)
        ChatPickerSort.NAME_ASC -> Comparator<CharacterSummary> { a, b -> collator.compare(a.name, b.name) }
        ChatPickerSort.NAME_DESC -> Comparator<CharacterSummary> { a, b -> collator.compare(b.name, a.name) }
    }
    return characters.sortedWith(
        compareByDescending<CharacterSummary> { it.id in pinnedIds }.then(rule),
    )
}
