package app.tellev.feature.wechat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BranchActivityKindTest {
    @Test
    fun `generating states and background unread map to activity kinds`() {
        assertNull(StoryBranchUiState().activityKind())
        assertEquals(
            BranchActivityKind.THINKING,
            StoryBranchUiState(isGenerating = true).activityKind(),
        )
        assertEquals(
            BranchActivityKind.STREAMING,
            StoryBranchUiState(isGenerating = true, streamingText = "正文").activityKind(),
        )
        assertEquals(
            BranchActivityKind.READY,
            StoryBranchUiState(unread = true).activityKind(),
        )
        assertEquals(
            BranchActivityKind.FAILED,
            StoryBranchUiState(unread = true, error = "失败").activityKind(),
        )
        // 窗口在前台时读到的错误不算后台未读。
        assertNull(StoryBranchUiState(error = "失败").activityKind())
        // 正在生成优先于未读标记。
        assertEquals(
            BranchActivityKind.STREAMING,
            StoryBranchUiState(isGenerating = true, streamingText = "正文", unread = true).activityKind(),
        )
    }
}
