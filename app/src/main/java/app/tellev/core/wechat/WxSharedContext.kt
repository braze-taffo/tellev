package app.tellev.core.wechat

/**
 * The shared context a feature module request carries: exactly the phone's own context family
 * (character card background, world books, recent story floors), built through the same
 * session-aware path as chat replies ([WechatComms.sharedContext]). Modules never collect
 * world books / story floors on their own — so session world-book settings, entry picks,
 * keyword / always-inject mode, the char budget and `{{user}}`/`{{char}}` expansion all apply.
 */
data class WxSharedContext(
    /** Card background (【剧情背景】): name + expanded description + scenario. */
    val characterContext: String = "",
    /** Attached world-book text (【世界设定】), session settings applied and macros expanded. */
    val worldText: String = "",
    /** Recent story floors (【最近剧情】) under the conversation's story-context settings. */
    val storyContext: String = "",
    /** The name `{{user}}` resolves to on this phone. */
    val userName: String = "User",
    /** The card's protagonist name (`{{char}}`); empty when no card is attached. */
    val characterName: String = "",
) {
    /** Expand story-written `{{user}}` / `{{char}}` in card, world-book, persona and user text. */
    fun expand(text: String): String =
        if (text.isBlank()) "" else WechatPromptKit.expandStoryNames(text, userName, characterName)

    val isEmpty: Boolean
        get() = characterContext.isBlank() && worldText.isBlank() && storyContext.isBlank()
}