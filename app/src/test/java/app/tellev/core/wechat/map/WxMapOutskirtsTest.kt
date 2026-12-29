package app.tellev.core.wechat.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 郊区山林带（2026-12-27 重做）：地形只长在噪声局部峰上——每张图 1~4 块草地绿斑、
 * 1~3 座山峰，绝不整片铺绿（首版按格子分档铺绿，46% 覆盖率 + 一排排同款三角被用户否决）。
 */
class WxMapOutskirtsTest {

    @Test
    fun `terrain noise stays in 0_1 and is deterministic per seed`() {
        for (seed in intArrayOf(0, 1, 12345, -7)) {
            var x = -0.35f
            while (x <= 1.35f + 1e-6f) {
                var y = -0.35f
                while (y <= 1.35f + 1e-6f) {
                    val n = wxMapTerrainNoise(x, y, seed)
                    assertTrue("noise=$n at ($x,$y) seed=$seed", n in 0f..1f)
                    assertEquals(n, wxMapTerrainNoise(x, y, seed), 1e-6f)
                    y += 0.17f
                }
                x += 0.13f
            }
        }
    }

    @Test
    fun `ridge noise is phase shifted away from the ground noise`() {
        // 山峰噪声与草地噪声错相：同一点两路值不同，山峰落点不会整组压在草地锚点上。
        val seeds = intArrayOf(101, 202, 303)
        var differs = 0
        for (seed in seeds) {
            var x = -0.3f
            while (x <= 1.3f) {
                if (wxMapRidgeNoise(x, 0.2f, seed) != wxMapTerrainNoise(x, 0.2f, seed)) differs++
                x += 0.1f
            }
        }
        assertTrue(differs > 30)
    }

    @Test
    fun `every seed gets a small deterministic set of meadow and ridge peaks`() {
        // 数量上限保证「郊区是背景肌理，宁少勿多」；至少 1 个保证任何图都不会光秃秃。
        // 确定性：同 seed 两次调用结果完全一致（布局每次现算，渲染不能抖）。
        val seeds = intArrayOf(0, 1, 101, 202, 2026, 12345, 424242, 777, -7, 980321)
        for (seed in seeds) {
            val meadows = wxMapMeadowPeaks(seed)
            val ridges = wxMapRidgePeaks(seed)
            assertTrue("seed=$seed 草地 ${meadows.size} 块", meadows.size in 1..WX_MAP_MEADOW_MAX)
            assertTrue("seed=$seed 山峰 ${ridges.size} 座", ridges.size in 1..WX_MAP_RIDGE_MAX)
            assertEquals(meadows, wxMapMeadowPeaks(seed))
            assertEquals(ridges, wxMapRidgePeaks(seed))
            // 降序：画布按顺序挑，弱峰先被陆地 / 海过滤掉时仍优先保留强峰。
            assertEquals(meadows.sortedByDescending { it.value }, meadows)
            assertEquals(ridges.sortedByDescending { it.value }, ridges)
            // 入选峰都在阈值之上；一个都不到阈值时保底取全局最高峰。
            assertTrue(meadows.all { it.value >= WX_MAP_MEADOW_MIN })
            assertTrue(ridges.all { it.value >= WX_MAP_RIDGE_MIN })
            for (p in meadows + ridges) {
                assertTrue("锚点在世界里：(${p.cx}, ${p.cy})", p.cx in -0.35f..1.35f && p.cy in -0.35f..1.35f)
            }
        }
    }

    @Test
    fun `edge inset leaves room for the peak body`() {
        // 锚点内缩后，峰体（半径 ≤ ~0.2 画布宽）不会被世界边线裁掉一半；
        // 内缩量必须小于世界 margin，否则会把所有锚点推到内容区里。
        assertTrue(WX_MAP_PEAK_EDGE_INSET > 0f)
        assertTrue(WX_MAP_PEAK_EDGE_INSET < WxMapRules.WORLD_MARGIN)
    }
}