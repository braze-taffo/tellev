package app.tellev.core.wechat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2026-12-26 实炸回归：模型在 `<think_nya>` 里写示例句「只输出时间标签 + `<wechat>`块 +
 * `<location>`块」时，旧的位置块正则把行内 `<location>` 当成真块开头，一路吞到末尾真正的
 * `</location>`，把整个 `<wechat>` 消息块也吃掉了；兜底路径把残留的两行漏成匿名气泡
 * （「块 +」「</game>」）。
 *
 * 两道保护：① 剥位置块前先剥思维块；② `<location>` 块的开 / 闭标签必须独占一行。
 */
class WechatLocationThinkRegressionTest {

    private val reply = """
        <think_nya>
        说明：只输出时间标签 + <wechat>块 + <location>块，外面可以套 <game>。
        </think_nya>
        <game>
        <CurrentDateTime>2026-12-25 23:59</CurrentDateTime>
        <wechat date="2026-12-25" chatType="群聊" chatName="面馆">
        [23:57] [文本]唐棠: 1点是吧？行，那就1点～
        [23:58] [定位]唐棠: 镜花商场|镜花路66号 四楼
        [23:58] [文本]何甜甜: 那我定个十二点半的闹钟
        </wechat>
        <location>
        zyy=林芝夏宅
        唐棠=镜花居酒屋
        </location>
        </game>
    """.trimIndent()

    @Test
    fun `think 里的行内 location 引用不会吃掉真正的 wechat 块`() {
        val body = WechatLocationOps.stripLocationBlocks(reply)
        assertTrue("wechat 块必须还在", body.contains("<wechat"))
        assertTrue("消息行必须还在", body.contains("唐棠: 1点是吧"))
        val lines = WechatReplyParser.parseLines(body)
        assertEquals(3, lines.size)
        assertEquals(listOf("唐棠", "唐棠", "何甜甜"), lines.map { it.sender })
    }

    @Test
    fun `独占一行的包裹标签永远不进气泡`() {
        val lines = WechatReplyParser.parseLines("<game>\n[12:00] [文本]甲: 你好\n</game>")
        assertEquals(1, lines.size)
        assertEquals("甲", lines.single().sender)
        assertEquals("你好", lines.single().text)
    }
}