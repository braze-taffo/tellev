package app.tellev.feature.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatBarsVisibilityTest {

    private fun newMachine(transitions: MutableList<Boolean> = mutableListOf()) =
        ChatBarsVisibility(initialVisible = true).also { it.onTransition = { transitions += it } }

    @Test
    fun `初始为显示且无转换`() {
        val transitions = mutableListOf<Boolean>()
        val bars = newMachine(transitions)
        assertTrue(bars.visible)
        assertTrue(transitions.isEmpty())
    }

    @Test
    fun `自动显示时拖动离开底部后停下重新收起`() {
        val bars = newMachine()
        bars.onDragStart(atBottom = true)
        bars.onDragMove(atBottom = false)
        bars.onDragSettled(atBottom = false)
        assertFalse(bars.visible)
        assertFalse(bars.settledAtBottom)
        // 滚回底部再走，循环往复。
        bars.onDragStart(atBottom = false)
        bars.onDragSettled(atBottom = true)
        assertTrue(bars.visible)
        bars.onDragStart(atBottom = true)
        bars.onDragMove(atBottom = false)
        bars.onDragSettled(atBottom = false)
        assertFalse(bars.visible)
    }

    @Test
    fun `双击唤出的三栏不被滚动收走`() {
        val bars = newMachine()
        bars.onTap()
        assertFalse(bars.visible)
        bars.onTap()
        assertTrue(bars.visible)
        // 手动显示：拖离底部停下保持显示，状态兜底也不收。
        bars.onDragStart(atBottom = true)
        bars.onDragMove(atBottom = false)
        bars.onDragSettled(atBottom = false)
        assertTrue(bars.visible)
        bars.onUserScrolledAway()
        assertTrue(bars.visible)
        // 滚回底部停下也不转回自动：手动态一直保持，再拖离底部依旧显示。
        bars.onDragStart(atBottom = false)
        bars.onDragSettled(atBottom = true)
        assertTrue(bars.visible)
        bars.onDragStart(atBottom = true)
        bars.onDragMove(atBottom = false)
        bars.onDragSettled(atBottom = false)
        assertTrue(bars.visible)
        // 只有再次双击（收起）才脱离手动态：之后滚回底部自动显示，拖离重新收起。
        bars.onTap()
        assertFalse(bars.visible)
        bars.onDragStart(atBottom = false)
        bars.onDragSettled(atBottom = true)
        assertTrue(bars.visible)
        bars.onDragStart(atBottom = true)
        bars.onDragMove(atBottom = false)
        bars.onDragSettled(atBottom = false)
        assertFalse(bars.visible)
    }

    @Test
    fun `状态兜底收起只作用于自动显示的三栏`() {
        val bars = newMachine()
        // 自动显示后滑离底部：兜底收起。
        bars.onDragStart(atBottom = false)
        bars.onDragSettled(atBottom = true)
        assertTrue(bars.visible)
        bars.onUserScrolledAway()
        assertFalse(bars.visible)
        // 已收起时再触发不产生转换。
        bars.onUserScrolledAway()
        assertFalse(bars.visible)
    }

    @Test
    fun `收起状态下滚到中途不恢复`() {
        val bars = newMachine()
        bars.onTap()
        assertFalse(bars.visible)
        bars.onDragStart(atBottom = true)
        bars.onDragMove(atBottom = false)
        bars.onDragSettled(atBottom = false)
        assertFalse(bars.visible)
    }

    @Test
    fun `在底部原地曳动不改变状态`() {
        val transitions = mutableListOf<Boolean>()
        val bars = newMachine(transitions)
        bars.onDragStart(atBottom = true)
        bars.onDragMove(atBottom = true)
        bars.onDragSettled(atBottom = true)
        assertTrue(bars.visible)
        assertTrue(transitions.isEmpty())
        assertFalse(bars.settledAtBottom)
    }

    @Test
    fun `底部起拖但事件流中断且停点远离时按停点兜底收起`() {
        val bars = newMachine()
        // 自动显示（停在底部）
        bars.onDragStart(atBottom = false)
        bars.onDragSettled(atBottom = true)
        assertTrue(bars.visible)
        // 在底部起拖，move 事件流被 WebView 卡片截断、未记录离开，
        // 停点远离底部：必然离开过，应收起而不是被原地曳动保护吞掉。
        bars.onDragStart(atBottom = true)
        bars.onDragSettled(atBottom = false)
        assertFalse(bars.visible)
    }

    @Test
    fun `滚回最底部停下时显示`() {
        val bars = newMachine()
        bars.onTap()
        assertFalse(bars.visible)
        bars.onDragStart(atBottom = false)
        bars.onDragSettled(atBottom = true)
        assertTrue(bars.visible)
        assertTrue(bars.settledAtBottom)
    }

    @Test
    fun `点击切换显隐`() {
        val bars = newMachine()
        bars.onTap()
        assertFalse(bars.visible)
        bars.onTap()
        assertTrue(bars.visible)
    }

    @Test
    fun `流式期间底部点击隐藏后保持隐藏`() {
        val bars = newMachine()
        // 停在最底部点一下隐藏
        bars.onTap()
        assertFalse(bars.visible)
        // 程序化滚动不会发事件；用户按住让流式停留也不改变状态
        assertFalse(bars.visible)
        // 滑动不改变状态，滚回底部才恢复
        bars.onDragStart(atBottom = true)
        bars.onDragMove(atBottom = false)
        bars.onDragSettled(atBottom = false)
        assertFalse(bars.visible)
        bars.onDragStart(atBottom = false)
        bars.onDragSettled(atBottom = true)
        assertTrue(bars.visible)
    }

    @Test
    fun `键盘弹出强制显示且收起不隐藏`() {
        val bars = newMachine()
        bars.onTap()
        assertFalse(bars.visible)
        bars.onImeChanged(open = true)
        assertTrue(bars.visible)
        bars.onImeChanged(open = false)
        assertTrue(bars.visible)
    }

    @Test
    fun `重置回到显示`() {
        val bars = newMachine()
        bars.onTap()
        assertFalse(bars.visible)
        bars.reset()
        assertTrue(bars.visible)
    }

    @Test
    fun `重复的落地与无效事件不产生多余转换`() {
        val transitions = mutableListOf<Boolean>()
        val bars = newMachine(transitions)
        bars.onDragSettled(atBottom = true) // 没有进行中的拖动
        bars.onTap()
        assertEquals(listOf(false), transitions)
        bars.onTap()
        assertEquals(listOf(false, true), transitions)
    }
}
