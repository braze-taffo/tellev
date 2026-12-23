package app.tellev.feature.chat

/**
 * 沉浸式聊天三栏（顶栏 / 底部导航栏 / 输入栏）显隐状态机。纯逻辑，可 JVM 单测。
 *
 * 规则（事件来源见 ChatScreen 的列表手势监听）：
 * - 拖动（含惯性）停下来时位于最底部：显示，并视为一次「到达底部」；这次拖动
 *   必须确实离开过最底部（在最底部原地曳动不算，避免把双击收起立刻顶回去）。
 *   这是「自动恢复」：只帮用户回到可输入状态，之后拖离底部停下时自动再收起。
 * - 拖动停下来时不在最底部：收起，但仅当当前显示不是用户双击手动唤出的——
 *   手动唤出的三栏只听双击，不被滚动收走。
 * - 双击消息区：切换（单击不算，见 ChatScreen 的手势监听）；双击唤出即转为
 *   手动显示。手动状态一直保持：之后无论怎么滚（包括滚回底部停下）都不会
 *   转回自动——已双击退出沉浸模式就不会再被滚动收起，除非再次双击收起。
 *   双击收起（进入沉浸模式）后滚回底部才「暂时」恢复显示，拖离底部再收起。
 * - 流式生成等程序化滚动：不触发任何事件，不改变状态。
 * - 键盘弹出：强制显示。
 * - [reset]：开关关闭 / 离开聊天页等场景直接回到显示。
 */
class ChatBarsVisibility(initialVisible: Boolean = true) {

    var visible: Boolean = initialVisible
        private set

    /** 状态变化回调（宿主用它镜像到 Compose state 驱动重组）。 */
    var onTransition: ((Boolean) -> Unit)? = null

    /** 最近一次显隐转换是否由「停在/到达最底部」引发（显示时用于吸附回底部）。 */
    var settledAtBottom: Boolean = false
        private set

    /** 当前显示是否为双击手动唤出：只听双击，滚到/离开底部都不把它转回自动。 */
    private var manualShow = false

    /** [manualShow] 的只读出口，供宿主的逐帧兜底采样免打扰手动唤出的三栏。 */
    val isManualShow: Boolean get() = manualShow

    private var dragging = false
    private var dragLeftBottom = false

    /** 用户手势开始拖动。[atBottom]：此刻列表是否停在最底部。 */
    fun onDragStart(atBottom: Boolean) {
        dragging = true
        dragLeftBottom = !atBottom
        settledAtBottom = false
    }

    /** 拖动/惯性过程中列表位置变化时调用（程序化滚动不会走到这里）。 */
    fun onDragMove(atBottom: Boolean) {
        if (dragging && !atBottom) dragLeftBottom = true
    }

    /** 手势（含惯性）停下来。[atBottom]：停点是否在最底部（或距底端阈值内，由调用方放宽）。 */
    fun onDragSettled(atBottom: Boolean) {
        if (!dragging) return
        dragging = false
        // 停点已不在底部：手势必然离开过底部。事件流被 WebView 卡片截断时
        // onDragMove 可能漏记「离开」，按停点兜底；停在底部不翻，保留原地曳动保护。
        if (!atBottom) dragLeftBottom = true
        if (!dragLeftBottom) {
            // 在底部原地曳动：不算到达事件，保持现状（避免把双击收起顶回去）。
            settledAtBottom = false
            return
        }
        settledAtBottom = atBottom
        when {
            // 到达底部只负责显示：手动唤出态保持不动（用户双击退出沉浸模式后，
            // 任何滚动都不再收起，只有下一次双击才改变），自动态照常恢复显示。
            atBottom -> set(true)
            !manualShow -> set(false)
        }
    }

    /** 点击消息区切换。双击唤出的显示是手动的，不被滚动自动收起。 */
    fun onTap() {
        settledAtBottom = false
        manualShow = !visible
        set(!visible)
    }

    /**
     * 恢复「双击退出沉浸模式」的钉住态：宿主把 [isManualShow] 镜像到 app 级流，
     * 重新进聊天页 / 切会话时用它在新建的状态机上还原手动唤出，否则一滚动
     * 就又被自动收起（等于悄悄回到沉浸模式）。
     */
    fun restoreManualShow() {
        if (visible) manualShow = true
    }

    /** 键盘弹出时强制显示；收起不改状态。 */
    fun onImeChanged(open: Boolean) {
        if (open) set(true)
    }

    /**
     * 兜底收起：用户已滑离底部停稳，但三栏仍是显示状态（手势事件可能被
     * WebView 卡片截断、或协程时序吞掉）。只收「自动显示」的三栏；双击
     * 手动唤出的仍然只听双击，不被滚动收走。
     */
    fun onUserScrolledAway() {
        if (!manualShow) set(false)
    }

    /** 外部要求回到显示（开关关闭、微信覆盖层打开等）。 */
    fun reset(show: Boolean = true) {
        dragging = false
        settledAtBottom = false
        manualShow = false
        set(show)
    }

    private fun set(value: Boolean) {
        if (visible == value) return
        visible = value
        onTransition?.invoke(value)
    }
}
