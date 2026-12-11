package app.tellev.core.quickreply

import kotlinx.serialization.Serializable

/**
 * Native, simplified port of SillyTavern's Quick Reply: a tree of buttons above the chat
 * input bar. Deliberately script-free — each leaf is one of two fixed behaviors:
 *  - insert (promptInput = false): tap appends [fixedContent] to the input box;
 *  - prompt  (promptInput = true): tap opens an input dialog, then fixed content + the
 *    entered text is placed into the input box (`%input%` placeholder in [fixedContent]
 *    marks where the entered text goes; plain concatenation otherwise).
 * Non-leaf nodes are submenus rendered as multi-level BottomSheet navigation.
 */
@Serializable
data class QuickReplyNode(
    val id: String,
    val name: String,
    /** True = submenu; leaves ignore [children]. Explicit flag so an empty submenu survives. */
    val folder: Boolean = false,
    val children: List<QuickReplyNode> = emptyList(),
    /** Leaf only: true = dialog input + concatenation, false = direct insertion. */
    val promptInput: Boolean = false,
    /** Leaf only: the fixed text placed into the input box. */
    val fixedContent: String = "",
) {
    val isFolder: Boolean get() = folder
}

@Serializable
data class QuickReplyConfig(
    val enabled: Boolean = true,
    val root: List<QuickReplyNode> = emptyList(),
)

/** Pure insertion helpers shared by the chips row, the menu sheet and the type-2 dialog. */
object QuickReplyInsert {

    /** Type 1: append [fixed] to the current input box contents (never overwrite). */
    fun insertToInput(current: String, fixed: String): String = when {
        current.isBlank() -> fixed
        else -> current + "\n" + fixed
    }

    /**
     * Type 2: combine [fixed] with the dialog [input]. A `%input%` placeholder inside
     * [fixed] marks the insertion point; otherwise the input is appended after the fixed
     * text (empty fixed = the input alone).
     */
    fun buildPromptResult(fixed: String, input: String): String = when {
        fixed.contains(PLACEHOLDER) -> fixed.replace(PLACEHOLDER, input)
        fixed.isBlank() -> input
        else -> fixed + "\n" + input
    }

    const val PLACEHOLDER: String = "%input%"
}

/** Pure tree helpers for navigating and transforming the quick-reply node tree by id path. */
object QuickReplyTree {

    /** Resolves the children list at [path] (empty path = the root list). Missing ids → null. */
    fun childrenAt(root: List<QuickReplyNode>, path: List<String>): List<QuickReplyNode>? {
        if (path.isEmpty()) return root
        val head = root.firstOrNull { it.id == path.first() } ?: return null
        return childrenAt(head.children, path.drop(1))
    }

    /** Replaces the children list at [path] via [transform]; missing ids return the root unchanged. */
    fun updateChildren(
        root: List<QuickReplyNode>,
        path: List<String>,
        transform: (List<QuickReplyNode>) -> List<QuickReplyNode>,
    ): List<QuickReplyNode> {
        if (path.isEmpty()) return transform(root)
        return root.map { node ->
            if (node.id != path.first()) node
            else node.copy(children = updateChildren(node.children, path.drop(1), transform))
        }
    }

    /** Finds a node anywhere in the tree by id. */
    fun find(root: List<QuickReplyNode>, id: String): QuickReplyNode? {
        for (node in root) {
            if (node.id == id) return node
            find(node.children, id)?.let { return it }
        }
        return null
    }
}
