package app.tellev.core.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 风格图裁剪选框几何（plugin computeCropResize 系列纯函数的移植对照）。 */
class StyleCropGeometryTest {

    private val rect = CropRect(10f, 20f, 100f, 80f)

    @Test
    fun `initial rect is the centered 80 percent square`() {
        val r = initialRect(400f, 300f)
        assertEquals(240f, r.w, 0.001f)
        assertEquals(240f, r.h, 0.001f)
        assertEquals(80f, r.x, 0.001f)
        assertEquals(30f, r.y, 0.001f)
    }

    @Test
    fun `move pans the rect within bounds`() {
        val moved = computeCropResize(rect, "move", 50f, 30f, 400f, 300f, aspectLocked = false)
        assertEquals(60f, moved.x, 0.001f)
        assertEquals(50f, moved.y, 0.001f)
        assertEquals(100f, moved.w, 0.001f)
        assertEquals(80f, moved.h, 0.001f)
        // 越界钳制
        val clamped = computeCropResize(rect, "move", 9999f, -9999f, 400f, 300f, aspectLocked = false)
        assertEquals(300f, clamped.x, 0.001f)
        assertEquals(0f, clamped.y, 0.001f)
    }

    @Test
    fun `locked corner drag keeps a square and clamps to bounds`() {
        val se = computeCropResize(rect, "se", 30f, 10f, 400f, 300f, aspectLocked = true)
        assertEquals(130f, se.w, 0.001f)
        assertEquals(130f, se.h, 0.001f)
        // 右下角拖出图片边界：越界方向停住
        val clamped = computeCropResize(CropRect(350f, 250f, 40f, 40f), "se", 100f, 100f, 400f, 300f, aspectLocked = true)
        assertEquals(50f, clamped.w, 0.001f)
        assertEquals(350f, clamped.x, 0.001f)
        assertEquals(250f, clamped.y, 0.001f)
    }

    @Test
    fun `locked resize enforces the minimum size`() {
        val shrunk = computeCropResize(rect, "nw", 500f, 500f, 400f, 300f, aspectLocked = true)
        assertEquals(STYLE_CROP_MIN, shrunk.w, 0.001f)
        assertEquals(STYLE_CROP_MIN, shrunk.h, 0.001f)
        assertEquals(rect.x + rect.w - STYLE_CROP_MIN, shrunk.x, 0.001f)
        assertEquals(rect.y + rect.h - STYLE_CROP_MIN, shrunk.y, 0.001f)
    }

    @Test
    fun `free aspect edges resize independently`() {
        val e = computeCropResize(rect, "e", 20f, 0f, 400f, 300f, aspectLocked = false)
        assertEquals(120f, e.w, 0.001f)
        assertEquals(80f, e.h, 0.001f)
        assertEquals(rect.x, e.x, 0.001f)
        val w = computeCropResize(rect, "w", 30f, 0f, 400f, 300f, aspectLocked = false)
        assertEquals(70f, w.w, 0.001f)
        assertEquals(40f, w.x, 0.001f)
        val n = computeCropResize(rect, "n", 0f, 15f, 400f, 300f, aspectLocked = false)
        assertEquals(65f, n.h, 0.001f)
        assertEquals(35f, n.y, 0.001f)
    }

    @Test
    fun `hitHandle prefers handles then move then null`() {
        val r = CropRect(10f, 10f, 100f, 100f)
        assertEquals("se", hitHandle(110f, 110f, r, 8f, aspectLocked = false))
        assertEquals("n", hitHandle(60f, 10f, r, 8f, aspectLocked = false))
        // 1:1 时边中点把手隐藏：同一点命中不到把手，落进框内按 move 处理
        assertEquals("move", hitHandle(60f, 10f, r, 8f, aspectLocked = true))
        assertEquals("move", hitHandle(50f, 50f, r, 8f, aspectLocked = false))
        assertNull(hitHandle(300f, 300f, r, 8f, aspectLocked = false))
    }

    @Test
    fun `normalizeSquare anchors the top left in place`() {
        val r = normalizeSquare(CropRect(10f, 5f, 120f, 60f), 400f, 300f)
        assertEquals(60f, r.w, 0.001f)
        assertEquals(60f, r.h, 0.001f)
        assertEquals(10f, r.x, 0.001f)
        assertEquals(5f, r.y, 0.001f)
        // 切换后仍钳在图片边界内（边长不小于最小值）
        val clamped = normalizeSquare(CropRect(380f, 290f, 40f, 24f), 400f, 300f)
        assertEquals(24f, clamped.w, 0.001f)
        assertEquals(376f, clamped.x, 0.001f)
        assertEquals(276f, clamped.y, 0.001f)
    }

    @Test
    fun `toBitmapPixels scales and clamps to the bitmap bounds`() {
        val px = toBitmapPixels(CropRect(0f, 0f, 200f, 100f), 800, 600, 400f, 300f)
        assertEquals(0, px.sx)
        assertEquals(0, px.sy)
        assertEquals(400, px.sw)
        assertEquals(200, px.sh)
        // 选框贴近右下边界时钳制
        val tail = toBitmapPixels(CropRect(300f, 200f, 200f, 200f), 800, 600, 400f, 300f)
        assertEquals(600, tail.sx)
        assertEquals(400, tail.sy)
        assertEquals(200, tail.sw)
        assertEquals(200, tail.sh)
    }
}
