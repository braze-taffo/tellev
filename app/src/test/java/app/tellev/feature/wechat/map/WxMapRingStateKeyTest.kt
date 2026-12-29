package app.tellev.feature.wechat.map

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 地图头像环动效查表键（2026-12-28 修）：联系人头像若关联了附近档案（转正 / 世界书扫描匹配），
 * 「新人波纹 / 敲门新回复」状态存在档案上、按 `nearby:<档案id>` 查；没档案的普通联系人
 * 用自身 key。修正前一律用 `contact:<id>` 查，世界书扫出的新人在地图上零动效（用户实报）。
 */
class WxMapRingStateKeyTest {

    private fun person(
        key: String,
        contactId: String?,
        nearbyId: String?,
        archiveId: String?,
    ): WxMapPerson = WxMapPerson(
        key = key,
        contactId = contactId,
        nearbyId = nearbyId,
        archivePersonId = archiveId,
        name = "人",
        avatarFile = null,
        mood = null,
        statusText = "",
        placeName = "某地",
        region = "",
        friend = false,
        profile = "",
        recentNotes = emptyList(),
    )

    @Test
    fun `contact avatar with a linked archive looks up the nearby key`() {
        // 世界书扫描匹配到已有联系人：地图画联系人那条，但动效状态在档案上。
        val linked = person(key = "contact:c1", contactId = "c1", nearbyId = null, archiveId = "a")
        assertEquals(wxMapNearbyPersonKey("a"), wxMapRingStateKey(linked))
    }

    @Test
    fun `plain contact keeps its own key`() {
        val plain = person(key = "contact:c1", contactId = "c1", nearbyId = null, archiveId = null)
        assertEquals("contact:c1", wxMapRingStateKey(plain))
    }

    @Test
    fun `nearby avatar keeps its nearby key`() {
        val nearby = person(key = "nearby:a", contactId = null, nearbyId = "a", archiveId = "a")
        assertEquals(wxMapNearbyPersonKey("a"), wxMapRingStateKey(nearby))
    }
}