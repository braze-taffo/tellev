package app.tellev.core.wechat.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 地图生成器（M1）：初始化 / 反馈重生成的 prompt 与 JSON 解析、保底模板（设计纪要 §1 / §14）。
 */
class WxMapGeneratorTest {

    // ------------------------------------------------------------------
    // 初始化解析
    // ------------------------------------------------------------------

    @Test fun `parse init reply accepts json fences and tolerant fields`() {
        val text = """
            下面是你要的地图：
            ```json
            {
              "worldName": "滨江市",
              "style": "现代都市",
              "places": [
                {"id":"p1","name":"家","type":"home","x":0.2,"y":0.3,"road":"人民路","region":"","description":"我住的地方"},
                {"name":"远方酒店","type":"other","x":0.5,"y":0.5,"region":"樱岛","description":"樱岛的酒店"},
                {"id":"p3","name":"缺坐标店","type":"cafe","x":"abc","y":1.7}
              ],
              "districts": [{"name":"老城区","side":"南侧","placeIds":["p1"]}],
              "fogRegions": [{"name":"樱岛","description":"海上的岛"}],
              "contactDefaults": [{"contactId":"c1","home":"家","hangouts":["咖啡店"]}],
              "myPlaceId": "p1"
            }
            ```
        """.trimIndent()
        val map = WxMapGenerator.parseInitReply(text, "session-1", 123L)!!
        assertEquals("session-1", map.id)
        assertEquals("滨江市", map.worldName)
        assertEquals(123L, map.createdAtMillis)
        assertEquals(3, map.places.size)
        // 合法坐标收下。
        assertEquals(0.2f, map.places[0].x, 1e-6f)
        assertEquals("home", map.places[0].type)
        assertEquals("ai", map.places[0].source)
        // 缺 id 自动补；远方地点 region 原样保留。
        assertEquals("p2", map.places[1].id)
        assertEquals("樱岛", map.places[1].region)
        // 非法坐标（非数字 / 越界）置 -1。
        assertEquals(-1f, map.places[2].x, 1e-6f)
        assertEquals(-1f, map.places[2].y, 1e-6f)
        assertEquals("cafe", map.places[2].type)
        assertEquals(1, map.districts.size)
        assertEquals(listOf("p1"), map.districts[0].placeIds)
        assertEquals("樱岛", map.fogRegions.single().name)
        assertEquals("家", map.contactDefaults.getValue("c1").home)
        assertEquals("p1", map.myPlaceId)
    }

    @Test fun `parse init reply without fences or with prose still finds the json object`() {
        val text = """
            好的，这是地图：
            {"worldName":"云梦泽","places":[{"id":"p1","name":"山门","x":0.4,"y":1.6}],"myPlaceId":"p1"}
        """.trimIndent()
        val map = WxMapGenerator.parseInitReply(text, "s2")!!
        assertEquals("云梦泽", map.worldName)
        assertEquals("other", map.places[0].type)
        // 越界坐标 → -1（视为缺坐标，交引擎补位）。
        assertEquals(0.4f, map.places[0].x, 1e-6f)
        assertEquals(-1f, map.places[0].y, 1e-6f)
    }

    @Test fun `parse init reply dedupes places by name and returns null on garbage`() {
        val dup = """
            {"places":[{"id":"p1","name":"家","x":0.1,"y":0.1},{"id":"p2","name":"家","x":0.9,"y":0.9}]}
        """.trimIndent()
        assertEquals(1, WxMapGenerator.parseInitReply(dup, "s3")!!.places.size)
        assertNull(WxMapGenerator.parseInitReply("模型抽风，不是 JSON", "s3"))
        assertNull(WxMapGenerator.parseInitReply("", "s3"))
    }

    @Test fun `init prompt carries shared context and expansion and min-unit rules`() {
        val prompt = WxMapGenerator.buildInitPrompt(
            WxMapGenerator.WxMapInitInput(
                characterBackground = "角色卡：林夏\n现代都市的插画师",
                worldBookText = "滨江市：虚构的沿海城市",
                storyContext = "第1层：阿澈走进咖啡店",
                contacts = listOf("c1｜林夏｜关系：青梅竹马"),
                momentLocations = listOf("滨江市·滨江路"),
                userInfo = "阿澈",
            ),
        )
        assertTrue(prompt.contains("6~16 个"))
        assertTrue(prompt.contains("合理扩展"))
        assertTrue(prompt.contains("最小单位"))
        assertTrue(prompt.contains("不要为每位住户单独建"))
        assertTrue(prompt.contains("走廊"))
        assertTrue(prompt.contains("远方区域单独列"))
        assertTrue(prompt.contains("0..1"))
        assertTrue(prompt.contains("两两点距"))
        assertTrue(prompt.contains("【世界书设定】"))
        assertTrue(prompt.contains("滨江市：虚构的沿海城市"))
        assertTrue(prompt.contains("【最近剧情（正文）】"))
        assertTrue(prompt.contains("阿澈走进咖啡店"))
        assertTrue(prompt.contains("c1｜林夏"))
        assertTrue(prompt.contains("myPlaceId"))
    }

    @Test fun `parse init reply drops indoor subspace places`() {
        val text = """
            {"worldName":"滨江市","places":[
              {"id":"p1","name":"星河公寓","type":"home","x":0.2,"y":0.3},
              {"id":"p2","name":"星河公寓走廊","type":"other","x":0.2,"y":0.31},
              {"id":"p3","name":"林夏的房间","type":"home","x":0.3,"y":0.3},
              {"id":"p4","name":"猫咖啡","type":"cafe","x":0.6,"y":0.6}]}
        """.trimIndent()
        val map = WxMapGenerator.parseInitReply(text, "s")!!
        assertEquals(listOf("星河公寓", "猫咖啡"), map.places.map { it.name })
    }

    // ------------------------------------------------------------------
    // 反馈重生成
    // ------------------------------------------------------------------

    @Test fun `feedback reply migrates manual names by place name`() {
        val current = WxMapGenerator.parseInitReply(
            """
            {"worldName":"滨江市","places":[
              {"id":"p1","name":"家","x":0.2,"y":0.3},
              {"id":"p2","name":"公司","x":0.7,"y":0.3}]}
            """.trimIndent(),
            "s4",
        )!!.let {
            // 用户把「家」改名为「小窝」。
            it.copy(places = it.places.map { p -> if (p.id == "p1") p.copy(manualName = "小窝") else p })
        }
        val reply = """
            ```json
            {"worldName":"滨江市","places":[
              {"id":"p1","name":"家","x":0.25,"y":0.35},
              {"id":"p2","name":"公司","x":0.7,"y":0.3},
              {"id":"p3","name":"医院","x":0.5,"y":0.8}]}
            ```
        """.trimIndent()
        val regenerated = WxMapGenerator.parseFeedbackReply(reply, current, 999L)!!
        assertEquals(3, regenerated.places.size)
        assertEquals("小窝", regenerated.places.first { it.id == "p1" }.manualName)
        assertNull(regenerated.places.first { it.id == "p2" }.manualName)
        assertEquals(0.25f, regenerated.places.first { it.id == "p1" }.x, 1e-6f)
        assertEquals("s4", regenerated.id)
    }

    @Test fun `feedback prompt carries the current map and only-fix instruction`() {
        val prompt = WxMapGenerator.buildFeedbackPrompt(
            """{"worldName":"滨江市"}""",
            "家和公司挨太近了",
            characterBackground = "角色卡：林夏",
            worldBookText = "世界书正文",
            storyContext = "最近剧情正文",
        )
        assertTrue(prompt.contains("\"worldName\":\"滨江市\""))
        assertTrue(prompt.contains("家和公司挨太近了"))
        assertTrue(prompt.contains("只改与反馈相关的字段"))
        assertTrue(prompt.contains("角色卡：林夏"))
        assertTrue(prompt.contains("世界书正文"))
        assertTrue(prompt.contains("最近剧情正文"))
    }

    @Test fun `feedback reply migrates manual name by id even when the name changed`() {
        val current = WxMapGenerator.parseInitReply(
            """{"worldName":"滨江市","places":[{"id":"p1","name":"家","x":0.2,"y":0.3}]}""",
            "s",
        )!!.let { it.copy(places = it.places.map { p -> p.copy(manualName = "小窝") }) }
        val reply = """{"worldName":"滨江市","places":[{"id":"p1","name":"星河公寓","x":0.3,"y":0.4}]}"""
        val regenerated = WxMapGenerator.parseFeedbackReply(reply, current, 1L)!!
        assertEquals("小窝", regenerated.places.single().manualName)
    }

    // ------------------------------------------------------------------
    // 保底模板
    // ------------------------------------------------------------------

    @Test fun `fallback map is a hand-placed modern city`() {
        val map = WxMapGenerator.fallbackMap("session-9", 42L)
        assertEquals("session-9", map.id)
        assertEquals(42L, map.createdAtMillis)
        val names = map.places.map { it.name }
        assertTrue(names.containsAll(listOf("家", "公司", "咖啡店")))
        assertTrue(map.places.all { it.source == "fallback" })
        // 坐标手排：都在画布内、互不重叠。
        for (a in map.places.indices) {
            for (b in a + 1 until map.places.size) {
                val d = WxMapLayoutMath.dist(
                    map.places[a].x, map.places[a].y, map.places[b].x, map.places[b].y,
                )
                assertTrue(d >= WxMapRules.OVERLAP)
            }
        }
        assertTrue(map.places.all { it.x in 0f..1f && it.y in 0f..1f })
        assertEquals("p-home", map.myPlaceId)
        // 保底模板直接过得了校验。
        assertTrue(WxMapEngineReal().validate(map).ok)
    }
}
