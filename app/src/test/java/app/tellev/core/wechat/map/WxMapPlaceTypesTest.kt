package app.tellev.core.wechat.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 地点类型体系（V6 docs/WECHAT_NEARBY_V6_DESIGN.md §1.2 / §2）：
 * DETACHED 独栋形态、labelOf 的「独栋住宅」改名与既有注记。
 */
class WxMapPlaceTypesTest {

    @Test fun `detached covers only single-household forms`() {
        // 独栋 = house / courtyard / cave；公寓 / 客栈 / 宗门 / 酒店是多家混住，不在其中。
        assertEquals(setOf("house", "courtyard", "cave"), WxMapPlaceTypes.DETACHED)
        assertFalse("apartment" in WxMapPlaceTypes.DETACHED)
        assertFalse("inn" in WxMapPlaceTypes.DETACHED)
        assertFalse("sect" in WxMapPlaceTypes.DETACHED)
        assertFalse("hotel" in WxMapPlaceTypes.DETACHED)
        // 独栋都在住宅类白名单里（能当住处的形态）。
        assertTrue(WxMapPlaceTypes.DETACHED.all { it in WxMapPlaceTypes.RESIDENTIAL })
    }

    @Test fun `house label is renamed to detached house`() {
        // V6 §1.2 / §2.4：「住宅」→「独栋住宅」。
        assertEquals("独栋住宅", WxMapPlaceTypes.labelOf("house"))
        assertEquals("独栋住宅", WxMapPlaceTypes.labelOf("home"))
        // 其它注记不变。
        assertEquals("公寓楼", WxMapPlaceTypes.labelOf("apartment"))
        assertEquals("宅院", WxMapPlaceTypes.labelOf("courtyard"))
        assertEquals("洞府", WxMapPlaceTypes.labelOf("cave"))
    }

    // ------------------------------------------------------------------
    // V7 七期：size / theme / scale / direction 纯函数表
    // ------------------------------------------------------------------

    @Test fun `size normalizes and falls back to the type default table`() {
        assertEquals("S", WxMapPlaceSizes.normalize("s"))
        assertEquals("L", WxMapPlaceSizes.normalize(" L "))
        assertEquals("", WxMapPlaceSizes.normalize("XL"))
        // 默认表：S 小店族 / M 普通建筑族 / L 大型设施族；未知类型按 M。
        assertEquals("S", WxMapPlaceSizes.defaultFor("cafe"))
        assertEquals("S", WxMapPlaceSizes.defaultFor("shop"))
        assertEquals("S", WxMapPlaceSizes.defaultFor("teahouse"))
        assertEquals("M", WxMapPlaceSizes.defaultFor("apartment"))
        assertEquals("M", WxMapPlaceSizes.defaultFor("inn"))
        assertEquals("M", WxMapPlaceSizes.defaultFor("cinema"))
        assertEquals("L", WxMapPlaceSizes.defaultFor("park"))
        assertEquals("L", WxMapPlaceSizes.defaultFor("hospital"))
        assertEquals("L", WxMapPlaceSizes.defaultFor("sect"))
        assertEquals("M", WxMapPlaceSizes.defaultFor("other"))
        // 合法值优先；空值按类型补。
        assertEquals("L", WxMapPlaceSizes.of("L", "cafe"))
        assertEquals("S", WxMapPlaceSizes.of("", "cafe"))
        assertEquals("M", WxMapPlaceSizes.of("bogus", "apartment"))
    }

    @Test fun `theme normalizes and marks the ancient family`() {
        assertEquals("ancient_ink", WxMapTheme.normalize("ANCIENT_INK"))
        assertEquals("modern_warm", WxMapTheme.normalize(""))
        assertEquals("modern_warm", WxMapTheme.normalize("cyberpunk"))
        assertFalse(WxMapTheme.isAncient("modern_warm"))
        assertFalse(WxMapTheme.isAncient("modern_dark"))
        assertTrue(WxMapTheme.isAncient("ancient_ink"))
        assertTrue(WxMapTheme.isAncient("xianxia_scroll"))
        assertTrue(WxMapTheme.isAncient("fantasy_parchment"))
    }

    @Test fun `scale maps to meters per canvas unit in four tiers`() {
        assertEquals(600f, WxMapScale.metersPerUnit("neighborhood"))
        assertEquals(2500f, WxMapScale.metersPerUnit("district"))
        assertEquals(10000f, WxMapScale.metersPerUnit("city"))
        assertEquals(40000f, WxMapScale.metersPerUnit("region"))
        // 空 / 非法按 district。
        assertEquals("district", WxMapScale.normalize(""))
        assertEquals(2500f, WxMapScale.metersPerUnit("planet"))
    }

    @Test fun `direction normalizes extracts and maps to ray angles`() {
        assertEquals("SE", WxMapDirection.normalize("东南"))
        assertEquals("N", WxMapDirection.normalize(" 北 "))
        assertEquals("C", WxMapDirection.normalize("中"))
        // 远方区域禁止 C。
        assertEquals("", WxMapDirection.normalize("C", allowCenter = false))
        assertEquals("E", WxMapDirection.extract("渡海往东的岛"))
        assertEquals("NW", WxMapDirection.extract("西北方向的雪山"))
        // 「东南」长词优先，不被拆成东 + 南。
        assertEquals("SE", WxMapDirection.extract("东南沿海"))
        assertEquals("", WxMapDirection.extract("遥远的地方"))
        // 角度：N 指上（-90°），E 0°，S +90°，W π。
        assertEquals((-Math.PI / 2).toFloat(), WxMapDirection.angle("N"), 1e-5f)
        assertEquals(0f, WxMapDirection.angle("E"), 1e-5f)
        assertEquals((Math.PI / 2).toFloat(), WxMapDirection.angle("S"), 1e-5f)
        assertEquals(Math.PI.toFloat(), WxMapDirection.angle("W"), 1e-5f)
        assertEquals(listOf("N", "E", "S", "W", "NE", "SE", "SW", "NW"), WxMapDirection.SPARE_ORDER)
    }
}
