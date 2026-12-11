package app.tellev.feature.wechat

import androidx.compose.ui.graphics.Color
import app.tellev.core.wechat.WX_WX_THEME_CLASSIC
import app.tellev.core.wechat.WX_WX_THEME_FOLLOW_APP
import app.tellev.core.wechat.WX_WX_THEME_NIGHT
import app.tellev.ui.theme.ThemeAccent
import app.tellev.ui.theme.lightColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 微信页换肤（跟随 App 主题）：派生只改品牌相关字段，中性色与语义彩色保持
 * 微信官方值；经典/夜间固定皮肤 == 官方两套常量板。
 */
class WxThemePaletteTest {

    private fun luminance(c: Color): Float {
        fun ch(v: Float): Float {
            val s = if (v <= 0.03928f) v / 12.92f else Math.pow(((v + 0.055f) / 1.055f).toDouble(), 2.4).toFloat()
            return s
        }
        return 0.2126f * ch(c.red) + 0.7152f * ch(c.green) + 0.0722f * ch(c.blue)
    }

    private fun contrast(a: Color, b: Color): Float {
        val la = luminance(a) + 0.05f
        val lb = luminance(b) + 0.05f
        return if (la > lb) la / lb else lb / la
    }

    /** 把 alpha 前景合成到底色上再算对比度（微信前景色多带透明度）。 */
    private fun composite(fg: Color, bg: Color): Color = Color(
        red = fg.red * fg.alpha + bg.red * (1f - fg.alpha),
        green = fg.green * fg.alpha + bg.green * (1f - fg.alpha),
        blue = fg.blue * fg.alpha + bg.blue * (1f - fg.alpha),
    )

    @Test fun `classic and night resolve to the stock palettes`() {
        assertEquals(WxLightPalette, resolveWxPalette(WX_WX_THEME_CLASSIC, appDark = false, accent = ThemeAccent.Warm))
        assertEquals(WxDarkPalette, resolveWxPalette(WX_WX_THEME_NIGHT, appDark = true, accent = ThemeAccent.Warm))
        assertEquals(WxDarkPalette, resolveWxPalette(WX_WX_THEME_NIGHT, appDark = false, accent = ThemeAccent.Warm))
        assertEquals(WxLightPalette, resolveWxPalette(WX_WX_THEME_CLASSIC, appDark = true, accent = ThemeAccent.Sakura))
    }

    @Test fun `follow mode brands with the accent primary and unknown values fall back to follow`() {
        val sakura = resolveWxPalette(WX_WX_THEME_FOLLOW_APP, appDark = false, accent = ThemeAccent.Sakura)
        assertEquals(ThemeAccent.Sakura.lightColors().primary, sakura.brand)
        // 未知设置值（旧版本数据、拼写错误）与 follow 同解
        assertEquals(sakura, resolveWxPalette("bogus", appDark = false, accent = ThemeAccent.Sakura))
        assertEquals(sakura, resolveWxPalette("", appDark = false, accent = ThemeAccent.Sakura))
    }

    @Test fun `skinning keeps neutral and semantic colors at the stock values`() {
        ThemeAccent.entries.forEach { accent ->
            listOf(false, true).forEach { dark ->
                val skinned = resolveWxPalette(WX_WX_THEME_FOLLOW_APP, dark, accent)
                val stock = if (dark) WxDarkPalette else WxLightPalette
                assertEquals("fg0 ${accent.name}", stock.fg0, skinned.fg0)
                assertEquals("fg1 ${accent.name}", stock.fg1, skinned.fg1)
                assertEquals("bg0 ${accent.name}", stock.bg0, skinned.bg0)
                assertEquals("bg1 ${accent.name}", stock.bg1, skinned.bg1)
                assertEquals("bg2 ${accent.name}", stock.bg2, skinned.bg2)
                assertEquals("line ${accent.name}", stock.line, skinned.line)
                assertEquals("link ${accent.name}", stock.link, skinned.link)
                assertEquals("red ${accent.name}", stock.red, skinned.red)
                assertEquals("tabInactive ${accent.name}", stock.tabInactive, skinned.tabInactive)
                assertEquals("redpacketTop ${accent.name}", stock.redpacketTop, skinned.redpacketTop)
                assertEquals("transferBg ${accent.name}", stock.transferBg, skinned.transferBg)
            }
        }
    }

    @Test fun `nine accents produce nine distinct brands in both modes`() {
        listOf(false, true).forEach { dark ->
            val brands = ThemeAccent.entries.map { resolveWxPalette(WX_WX_THEME_FOLLOW_APP, dark, it).brand }
            assertEquals(9, brands.toSet().size)
        }
    }

    @Test fun `bubble and cover stay readable in every skinned palette`() {
        ThemeAccent.entries.forEach { accent ->
            listOf(false, true).forEach { dark ->
                val p = resolveWxPalette(WX_WX_THEME_FOLLOW_APP, dark, accent)
                // 气泡上的文字是 fg0（先按板底合成它的透明度）。亮模式黑字浅泡要求
                // WCAG AA（≥4.5）；暗模式是官方绿底白字风格（官方板自身约 2.3），
                // 只要求不低于官方水准的 3.0。
                val ink = composite(p.fg0, p.bg0)
                val minContrast = if (dark) 3.0f else 4.5f
                assertTrue(
                    "bubble contrast ${accent.name} dark=$dark ${contrast(ink, p.bubbleMine)}",
                    contrast(ink, p.bubbleMine) >= minContrast,
                )
                // 朋友圈封面是深渐变，上面压白色昵称与头像描边
                assertTrue("coverTop ${accent.name}", luminance(p.coverTop) < 0.2f)
                assertTrue("coverBottom ${accent.name}", luminance(p.coverBottom) < 0.05f)
                // 按压态必须与常态可区分
                assertNotEquals("brandPressed ${accent.name}", p.brand, p.brandPressed)
            }
        }
    }
}
