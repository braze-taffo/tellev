package app.tellev.core.wechat

import org.junit.Assert.assertEquals
import org.junit.Test

class WechatAvatarCropTest {

    @Test fun `tall image crops five percent from the top`() {
        // 用户举的例子：宽 100 高 200，从顶部 5%（=10）处向下裁一个 100 的正方形。
        assertEquals(AvatarCropWindow(left = 0, top = 10, side = 100), avatarCropWindow(100, 200))
    }

    @Test fun `wide image centers horizontally and takes the full height`() {
        val window = avatarCropWindow(200, 100)
        assertEquals(50, window.left)
        // 窗口已占满图高，5% 偏移被压回顶部。
        assertEquals(0, window.top)
        assertEquals(100, window.side)
    }

    @Test fun `square image is taken whole`() {
        assertEquals(AvatarCropWindow(0, 0, 1024), avatarCropWindow(1024, 1024))
    }

    @Test fun `slightly tall image never slides past the bottom`() {
        // 5% of 1536 = 76，但窗口底不能超过图高：76 < 512，正常偏移。
        assertEquals(AvatarCropWindow(0, 76, 1024), avatarCropWindow(1024, 1536))
        // 富余不够 5%（20 < 41）时贴着可用的最大偏移取。
        assertEquals(AvatarCropWindow(0, 20, 800), avatarCropWindow(800, 820))
    }

    @Test fun `moderate portrait keeps the person's head`() {
        // 常见生图竖版 832×1216：5% = 60。
        assertEquals(AvatarCropWindow(0, 60, 832), avatarCropWindow(832, 1216))
    }
}
