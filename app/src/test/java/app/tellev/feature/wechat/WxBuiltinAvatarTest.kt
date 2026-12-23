package app.tellev.feature.wechat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「我」内置默认头像的存储解析：`builtin:<id>` 与旧版 `builtin:<序号>` 的兼容映射。
 * 列表换版后旧数据不能错位，也不该因未知 id 崩溃（WxMeAvatar 会落到兜底分支）。
 */
class WxBuiltinAvatarTest {

    @Test
    fun `eight avatars with unique ids`() {
        assertEquals(8, WX_DEFAULT_AVATARS.size)
        assertEquals(WX_DEFAULT_AVATARS.size, WX_DEFAULT_AVATARS.map { it.id }.toSet().size)
    }

    @Test
    fun `resolves new id format`() {
        assertEquals(
            app.tellev.R.drawable.wx_avatar_mono_01,
            wxBuiltinAvatarRes("builtin:mono_01"),
        )
        assertEquals("mono_01", wxBuiltinAvatarId("builtin:mono_01"))
    }

    @Test
    fun `legacy numeric index maps to matching mono id`() {
        // 旧版 builtin:<i> 的第 i 张矢量图 → 新 mono_0i，逐位对齐不换版错位。
        for (i in 1..8) {
            assertEquals("mono_%02d".format(i), wxBuiltinAvatarId("builtin:$i"))
            assertNotNull(wxBuiltinAvatarRes("builtin:$i"))
        }
    }

    @Test
    fun `non builtin or unknown id returns null`() {
        assertNull(wxBuiltinAvatarId("user/avatars/av-me-1.png"))
        assertNull(wxBuiltinAvatarId(""))
        assertNull(wxBuiltinAvatarId("builtin:"))
        assertNull(wxBuiltinAvatarId("builtin:nope"))
        assertNull(wxBuiltinAvatarRes("builtin:9"))
    }

    @Test
    fun `every drawable reference is a valid resource int`() {
        WX_DEFAULT_AVATARS.forEach { assertTrue(it.res != 0) }
    }
}
