package app.tellev.core.wechat.map

import app.tellev.core.wechat.WX_MAP_SCHEMA_CURRENT
import app.tellev.core.wechat.WxDistrict
import app.tellev.core.wechat.WxMapData
import app.tellev.core.wechat.WxPlace
import app.tellev.core.wechat.WxTerrain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 地图生成器（V2 §10.2–§10.4 / §4.4）：初始化 / 全量 / 增量的 prompt 与 JSON 解析、保底模板。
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
        assertEquals("house", map.places[0].type)
        assertEquals("ai", map.places[0].source)
        // 名称即 ID：id 不再自动补；远方地点 region 原样保留。
        assertEquals("", map.places[1].id)
        assertEquals("樱岛", map.places[1].region)
        // 非法坐标（非数字 / 越界）置 -1。
        assertEquals(-1f, map.places[2].x, 1e-6f)
        assertEquals(-1f, map.places[2].y, 1e-6f)
        assertEquals("cafe", map.places[2].type)
        assertEquals(1, map.districts.size)
        // 旧协议 placeIds 里的 id 引用按「id → 地点名」换算成名字。
        assertEquals(listOf("家"), map.districts[0].places)
        assertEquals("樱岛", map.fogRegions.single().name)
        assertEquals("家", map.contactDefaults.getValue("c1").home)
        assertEquals("家", map.myPlace)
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

    @Test fun `init prompt carries the v2 protocol sections and name-is-id rules`() {
        val prompt = WxMapGenerator.buildInitPrompt(
            WxMapGenerator.WxMapInitInput(
                context = app.tellev.core.wechat.WxModuleContext(
                    character = "角色卡：林夏\n现代都市的插画师",
                    worldBook = "滨江市：虚构的沿海城市",
                    story = "第1层：阿澈走进咖啡店",
                    chats = "与林夏的聊天记录：……",
                    contacts = "- 林夏，关系：青梅竹马，身份：插画师",
                    nearby = "- 苏清，女｜身份：店主｜常在地点：猫咖啡",
                    feed = "- 陈默：夜市好吵（在夜市）",
                    me = "阿澈",
                ),
                existingFogRegions = listOf("樱岛"),
            ),
        ).joined()
        // §10.2 关键句。
        assertTrue(prompt.contains("地点名就是地点的唯一标识，全图不能重名"))
        assertTrue(prompt.contains("10~16 个"))
        // V7 §3.4：坐标区间收紧到 0.08..0.92、点距下限提到 0.06。
        assertTrue(prompt.contains("x/y ∈ 0.08..0.92"))
        assertTrue(prompt.contains("两两点距 ≥ 0.06"))
        assertTrue(prompt.contains("地点名全图唯一"))
        assertTrue(prompt.contains("禁止建筑内部空间"))
        assertTrue(prompt.contains("【世界观（角色卡）】"))
        assertTrue(prompt.contains("现代都市的插画师"))
        assertTrue(prompt.contains("【世界书设定】"))
        assertTrue(prompt.contains("【最近剧情（正文）】"))
        assertTrue(prompt.contains("【微信聊天记录】"))
        assertTrue(prompt.contains("【微信联系人】（home / work / hangouts 用地点名）"))
        // 联系人朋友圈材料已删（定位外泄联系人行踪），提示词不再出这一段。
        assertFalse(prompt.contains("【联系人朋友圈】"))
        assertTrue(prompt.contains("【已互动的附近的人】"))
        assertTrue(prompt.contains("常在地点：猫咖啡"))
        assertTrue(prompt.contains("【同城动态】"))
        assertTrue(prompt.contains("【我的身份】阿澈"))
        assertTrue(prompt.contains("【已有远方区域（沿用，不另起名）】樱岛"))
        // 输出协议：没有 id，districts 用 places、myPlace 用地点名。
        assertFalse(prompt.contains("\"id\":"))
        // V7 §3.2 完整 JSON：places / districts / fogRegions 拆行、地点带 size 与 direction。
        assertTrue(prompt.contains("\"theme\": \"modern_warm\""))
        assertTrue(prompt.contains("{\"name\": \"地点名\", \"type\": \"见【地点类型】\", \"size\": \"M\","))
        assertTrue(prompt.contains("\"myPlace\": \"我默认所在本地地点的名字\""))
        assertFalse(prompt.contains("\"myPlaceId\""))
    }

    @Test fun `init prompt skips empty sections and the existing-place list`() {
        val prompt = WxMapGenerator.buildInitPrompt(WxMapGenerator.WxMapInitInput()).joined()
        assertFalse(prompt.contains("【微信聊天记录】"))
        assertFalse(prompt.contains("【材料里出现过的地名】"))
        assertFalse(prompt.contains("【已互动的附近的人】"))
    }

    @Test fun `init prompt forces me onto the map and asks the ai to infer a missing identity`() {
        val prompt = WxMapGenerator.buildInitPrompt(WxMapGenerator.WxMapInitInput()).joined()
        // 「我」不再是可选字段：规则 10 明确 myPlace / myHomes 的产出要求（V7 重排编号）。
        assertTrue(prompt.contains("10. 必须把「我」放到地图上"))
        assertTrue(prompt.contains("有明确住处时至少 1 个"))
        // 没有身份材料时提示 AI 从正文 / 角色卡 / 世界书推断，而不是不给就跳过。
        assertTrue(prompt.contains("【我的身份】（材料里没有提供我的身份"))
    }

    @Test fun `my place falls back to the first local home and home list drops remote places`() {
        val text = """
            {"places":[
              {"name":"小窝","type":"house","x":0.2,"y":0.2},
              {"name":"远方酒店","type":"other","region":"樱岛","x":-1,"y":-1}
            ],"myPlace":"远方酒店","myHomes":["小窝","远方酒店"]}
        """.trimIndent()
        val map = WxMapGenerator.parseInitReply(text, "s")!!
        // 远端地点不是 myPlace 的合法落点 → 回落第一个本地住处。
        assertEquals("小窝", map.myPlace)
        assertEquals(listOf("小窝"), map.myHomes)
    }

    @Test fun `my fog region only keeps a declared region name`() {
        val text = """
            {"places":[{"name":"小窝","type":"house","x":0.2,"y":0.2}],
             "fogRegions":[{"name":"樱岛","description":"海上的岛"}],
             "myPlace":"小窝","myFogRegion":"不存在的地方"}
        """.trimIndent()
        assertEquals("", WxMapGenerator.parseInitReply(text, "s")!!.myFogRegion)
        val valid = text.replace("不存在的地方", "樱岛")
        assertEquals("樱岛", WxMapGenerator.parseInitReply(valid, "s")!!.myFogRegion)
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
    // 全量替换 prompt（§10.3）
    // ------------------------------------------------------------------

    @Test fun `full prompt carries the star list the nearby note and rule 8`() {
        val existing = listOf(
            WxPlace(name = "小窝", renamedByUser = true),
            WxPlace(name = "滨江路咖啡店"),
            WxPlace(name = "待规划的店", planned = false),
        )
        val prompt = WxMapGenerator.buildFullPrompt(
            WxMapGenerator.WxMapInitInput(
                context = app.tellev.core.wechat.WxModuleContext(nearby = "- 苏清｜常在地点：猫咖啡"),
                existingPlaces = existing,
            ),
        ).joined()
        assertTrue(prompt.contains("【任务】用户要求重新规划微信地图"))
        assertTrue(prompt.contains("【现有地图的地点名】（★ = 用户亲手改过名，新地图里对应的地点必须沿用这个名字）"))
        assertTrue(prompt.contains("★小窝"))
        assertTrue(prompt.contains("滨江路咖啡店"))
        // V7 §3.5：全量模式追加规则 13 / 14（不再用重复的「8.」编号）。
        assertTrue(prompt.contains("13. 材料里明确出现的地名、以及带 ★ 标记的用户自定义名称必须保留，不可删改；"))
        // 「已互动的附近的人」段加常在地点仅供参考。
        assertTrue(prompt.contains("【已互动的附近的人】（他们现在的常在地点仅供参考）"))
        assertTrue(prompt.contains("【材料里出现过的地名】"))
    }

    // ------------------------------------------------------------------
    // 增量 prompt 与解析（§10.4）
    // ------------------------------------------------------------------

    @Test fun `incremental prompt carries the delta protocol and rules verbatim`() {
        val prompt = WxMapGenerator.buildIncrementalPrompt(
            context = app.tellev.core.wechat.WxModuleContext(
                character = "角色卡：林夏",
                worldBook = "世界书正文",
                story = "最近剧情正文",
                contacts = "- 林夏，关系：青梅竹马",
            ),
            placesTable = listOf("★小窝｜home｜人民路｜江畔区｜0.20, 0.30｜我住的地方", "○新地名｜other｜｜｜无坐标｜"),
            userFeedback = "家和公司挨太近了",
        ).joined()
        assertTrue(prompt.contains("其余地点一个字都不要动"))
        assertTrue(prompt.contains("【世界观（角色卡）】"))
        assertTrue(prompt.contains("角色卡：林夏"))
        assertTrue(prompt.contains("【世界书设定】"))
        assertTrue(prompt.contains("【最近剧情（正文）】"))
        assertTrue(prompt.contains("【微信联系人】（home / work / hangouts 用地点名）"))
        assertTrue(prompt.contains("【现有地点】每行：名字｜类型｜道路｜片区｜坐标｜描述（★ = 用户改过名；○ = 待规划，没有坐标）"))
        assertTrue(prompt.contains("★小窝｜home｜人民路｜江畔区｜0.20, 0.30｜我住的地方"))
        assertTrue(prompt.contains("○新地名｜other｜｜｜无坐标｜"))
        assertTrue(prompt.contains("【用户反馈】"))
        assertTrue(prompt.contains("家和公司挨太近了"))
        // 输出协议键。
        assertTrue(prompt.contains("\"add\""))
        assertTrue(prompt.contains("\"update\""))
        assertTrue(prompt.contains("\"newName?\""))
        assertTrue(prompt.contains("\"remove\""))
        assertTrue(prompt.contains("\"districts\""))
        assertTrue(prompt.contains("\"note\""))
        // 规则 1–7 关键句。
        assertTrue(prompt.contains("1. 没被反馈点名的地点，不要出现在 add / update / remove 里。"))
        assertTrue(prompt.contains("★ 地点的名字不能被改，除非用户明确要求。"))
        assertTrue(prompt.contains("○ 待规划地名：走 update 补 x / y / road / description"))
        assertTrue(prompt.contains("本地地点总数（含新增）不超过 16"))
        assertTrue(prompt.contains("【微信联系人】里有人住 / 工作的地点不要删"))
        assertTrue(prompt.contains("6. districts 只输出受影响的片区（新增或成员变化），places 用地点名，direction 给明确罗盘方位。"))
        assertTrue(prompt.contains("7. 远方地点走 add，region 填区域名、坐标 -1。"))
    }

    @Test fun `default incremental feedback is the design verbatim`() {
        assertEquals(
            "规划所有待规划地名，并检查结构（道路是否成路、片区是否合理）；没有问题就只输出空数组和 note。",
            WxMapGenerator.DEFAULT_INC_FEEDBACK,
        )
    }

    @Test fun `place table rows mark renamed and unplanned places`() {
        val map = WxMapData(
            places = listOf(
                WxPlace(name = "小窝", type = "home", x = 0.2f, y = 0.3f, road = "人民路", renamedByUser = true),
                WxPlace(name = "新地名", planned = false),
                WxPlace(name = "咖啡店", type = "cafe", x = 0.5f, y = 0.5f),
            ),
            districts = listOf(WxDistrict(name = "江畔区", places = listOf("小窝"))),
        )
        val rows = WxMapGenerator.placeTableRows(map)
        assertEquals(3, rows.size)
        assertTrue(rows[0].startsWith("★小窝｜home｜人民路｜江畔区｜0.20, 0.30"))
        assertTrue(rows[1].startsWith("○新地名"))
        assertTrue(rows[1].contains("无坐标"))
        assertTrue(rows[2].startsWith("咖啡店｜cafe"))
    }

    @Test fun `parse increment reply reads add update remove districts and note`() {
        val text = """
            好的：
            ```json
            {
              "add": [{"name":"新公园","type":"park","x":0.8,"y":0.2,"road":"","region":"","description":"散步"}],
              "update": [{"name":"小窝","y":0.35,"description":"装修过了"},
                         {"name":"咖啡店","newName":"梧桐街咖啡店","type":"cafe"}],
              "remove": ["网吧"],
              "districts": [{"name":"江畔区","side":"南侧","places":["小窝","新公园"]}],
              "note": "挪了小窝，删了网吧"
            }
            ```
        """.trimIndent()
        val result = WxMapGenerator.parseIncrementReply(text)!!
        assertEquals(1, result.add.size)
        assertEquals("新公园", result.add[0].name)
        assertEquals(0.8f, result.add[0].x, 1e-6f)
        assertEquals(2, result.update.size)
        // update 只收给出来的字段；坐标非法 / 缺省按 null 处理。
        assertNull(result.update[0].x)
        assertEquals(0.35f, result.update[0].y!!, 1e-6f)
        assertEquals("装修过了", result.update[0].description)
        assertNull(result.update[0].newName)
        assertEquals("梧桐街咖啡店", result.update[1].newName)
        assertEquals("cafe", result.update[1].type)
        assertEquals(listOf("网吧"), result.remove)
        assertEquals("小窝", result.districts.single().places.first())
        assertEquals("挪了小窝，删了网吧", result.note)
    }

    @Test fun `parse increment reply returns null on garbage and tolerates missing keys`() {
        assertNull(WxMapGenerator.parseIncrementReply("不是 JSON"))
        val bare = WxMapGenerator.parseIncrementReply("""{"note":"没动"}""")!!
        assertEquals(0, bare.add.size)
        assertEquals(0, bare.update.size)
        assertEquals(0, bare.remove.size)
        assertEquals("没动", bare.note)
    }

    @Test fun `new init replies are born on the v2 map schema`() {
        val map = WxMapGenerator.parseInitReply(
            """{"worldName":"滨江市","places":[{"name":"家","x":0.2,"y":0.3}],"districts":[{"name":"老城区","places":["家"]}],"myPlace":"家"}""",
            "s",
        )!!
        // schema 已是 v2：迁移器不会再动它。
        assertEquals(WX_MAP_SCHEMA_CURRENT, map.mapSchema)
        assertEquals("家", map.districts.single().places.single())
        assertEquals("家", map.myPlace)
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
        assertEquals("家", map.myPlace)
        assertEquals(listOf("家"), map.myHomes)
        // 保底模板直接过得了校验。
        assertTrue(WxMapEngineReal().validate(map).ok)
    }

    // ------------------------------------------------------------------
    // 类型体系 v3：建筑形态（home 退出枚举）+ 我的住处（属性）
    // ------------------------------------------------------------------

    @Test fun `types normalize to building forms with legacy mapping`() {
        val text = """
            {"worldName":"x","places":[
              {"name":"家","type":"home","x":0.2,"y":0.2},
              {"name":"路口","type":"road","x":0.4,"y":0.4},
              {"name":"健身房","type":"gym","x":0.6,"y":0.6},
              {"name":"城堡","type":"castle","x":0.8,"y":0.8}
            ]}
        """.trimIndent()
        val map = WxMapGenerator.parseInitReply(text, "s")!!
        assertEquals(
            listOf("house", "other", "gym", "other"),
            map.places.map { it.type },
        )
    }

    @Test fun `my homes keep known place names and drop unknown ones`() {
        val text = """
            {"worldName":"x","places":[
              {"name":"小窝","type":"house","x":0.2,"y":0.2},
              {"name":"老家","type":"house","x":0.8,"y":0.8}
            ],"myHomes":["小窝","老家","不存在"]}
        """.trimIndent()
        val map = WxMapGenerator.parseInitReply(text, "s")!!
        assertEquals(listOf("小窝", "老家"), map.myHomes)
    }

    @Test fun `init and incremental prompts carry the detached-house count rule`() {
        // V6 §1.6（V7 §3.4 规则 12 沿用）：设定全出、无设定时现代 ≤1 / 古代修仙 ≤2。
        val init = WxMapGenerator.buildInitPrompt(WxMapGenerator.WxMapInitInput()).joined()
        assertTrue(init.contains("独栋（府邸/别墅/宅院/洞府）的数量"))
        assertTrue(init.contains("现代都市最多 1 处，古代/修仙最多 2 处"))
        val full = WxMapGenerator.buildFullPrompt(WxMapGenerator.WxMapInitInput()).joined()
        assertTrue(full.contains("独栋（府邸/别墅/宅院/洞府）的数量"))
        val inc = WxMapGenerator.buildIncrementalPrompt(
            context = app.tellev.core.wechat.WxModuleContext(),
            placesTable = listOf("家｜house｜｜｜无坐标｜"),
            userFeedback = WxMapGenerator.DEFAULT_INC_FEEDBACK,
        ).joined()
        assertTrue(inc.contains("独栋（府邸 / 别墅 / 宅院 / 洞府）的数量"))
        assertTrue(inc.contains("现有图的独栋数已经够了就不再加"))
    }

    // ------------------------------------------------------------------
    // V7 七期契约：theme / scale / terrain / size / direction
    // ------------------------------------------------------------------

    /** 提示词里「1. 」「2. 」这类编号行取出来（按出现顺序）。 */
    private fun ruleNumbers(prompt: String): List<Int> =
        Regex("(?m)^(\\d+)\\. ").findAll(prompt).map { it.groupValues[1].toInt() }.toList()

    @Test fun `parse init reply reads v7 theme scale terrain size and directions`() {
        val text = """
            {
              "worldName": "滨江市",
              "theme": "ancient_ink",
              "scale": "city",
              "terrain": [{"type":"sea","side":"E","name":"东海"},{"type":"river","side":"西北","name":"碧落江"}],
              "places": [
                {"name":"家","type":"house","size":"l","x":0.2,"y":0.3},
                {"name":"小店","type":"cafe","x":0.4,"y":0.5}
              ],
              "districts": [
                {"name":"老城区","direction":"东南","places":["家"]},
                {"name":"码头区","side":"城市东侧","places":["小店"]}
              ],
              "fogRegions": [
                {"name":"樱岛","description":"渡海往东的岛"},
                {"name":"北境","direction":"中","description":"极北"}
              ],
              "myPlace": "家"
            }
        """.trimIndent()
        val map = WxMapGenerator.parseInitReply(text, "s")!!
        assertEquals("ancient_ink", map.theme)
        assertEquals("city", map.scale)
        assertEquals(listOf(WxTerrain("sea", "E", "东海"), WxTerrain("river", "NW", "碧落江")), map.terrain)
        assertEquals("L", map.places[0].size)
        // 缺 size → 留空串，布局时按类型默认表补（老档同口径，不迁移）。
        assertEquals("", map.places[1].size)
        assertEquals("SE", map.districts[0].direction)
        // direction 缺失 → 从 side 文字提取。
        assertEquals("E", map.districts[1].direction)
        // 远方区域：缺 direction 从 description 提取；C 非法 → 再从 description「极北」提取 N。
        assertEquals("E", map.fogRegions[0].direction)
        assertEquals("N", map.fogRegions[1].direction)
    }

    @Test fun `invalid v7 enums fall back per the tables`() {
        val text = """
            {"theme":"nope","scale":"galaxy",
             "terrain":[{"type":"lava","side":"E"},{"type":"sea","side":"C"},{"type":"forest","side":"W"}],
             "places":[{"name":"家","type":"house","size":"XL","x":0.2,"y":0.2}]}
        """.trimIndent()
        val map = WxMapGenerator.parseInitReply(text, "s")!!
        assertEquals("modern_warm", map.theme)
        assertEquals("district", map.scale)
        // 非法类型 / 非法方位丢弃，合法项保留。
        assertEquals(listOf(WxTerrain("forest", "W")), map.terrain)
        assertEquals("", map.places.single().size)
    }

    @Test fun `init prompt carries the v7 sections and twelve unique rule numbers`() {
        val prompt = WxMapGenerator.buildInitPrompt(WxMapGenerator.WxMapInitInput()).joined()
        assertTrue(prompt.contains("【地图主题（theme 只能取以下值）】"))
        assertTrue(prompt.contains("【地图尺度（scale 只能取以下值）】"))
        assertTrue(prompt.contains("【自然地貌（terrain）】"))
        assertTrue(prompt.contains("【占地规模（size）】"))
        assertTrue(prompt.contains("\"theme\": \"modern_warm\""))
        assertTrue(prompt.contains("\"size\": \"M\""))
        assertTrue(prompt.contains("\"direction\": \"C\""))
        assertTrue(prompt.contains("x/y ∈ 0.08..0.92"))
        assertTrue(prompt.contains("两两点距 ≥ 0.06"))
        // myHomes 表述只剩一个口径：有住处至少 1 个，仅无固定居所才可空。
        assertTrue(prompt.contains("仅当设定明确无固定居所时才可给空数组"))
        assertFalse(prompt.contains("myHomes 写我的住处（本地地点名，至少 1 个"))
        // 规则编号 1..12 各出现一次。
        assertEquals((1..12).toList(), ruleNumbers(prompt))
    }

    @Test fun `full prompt appends rules 13 and 14 instead of a duplicate 8`() {
        val prompt = WxMapGenerator.buildFullPrompt(
            WxMapGenerator.WxMapInitInput(existingFogRegions = listOf("樱岛")),
        ).joined()
        assertTrue(prompt.contains("重新划分片区；远方区域默认沿用，重大扩展才新增"))
        assertTrue(prompt.contains("13. 材料里明确出现的地名"))
        assertTrue(prompt.contains("14. 若材料中已给出【已有远方区域】"))
        assertFalse(prompt.contains("8. 材料里明确出现的地名"))
        assertEquals((1..14).toList(), ruleNumbers(prompt))
    }

    @Test fun `incremental prompt carries size direction and the 0_06 gap rule`() {
        val prompt = WxMapGenerator.buildIncrementalPrompt(
            context = app.tellev.core.wechat.WxModuleContext(),
            placesTable = listOf("家｜house｜人民路｜老城区｜0.20, 0.30｜我住的地方"),
            userFeedback = WxMapGenerator.DEFAULT_INC_FEEDBACK,
        ).joined()
        assertTrue(prompt.contains("\"add\":    [{\"name\",\"type\",\"size\""))
        assertTrue(prompt.contains("\"update\": [{\"name\",\"newName?\",\"type?\",\"size?\""))
        assertTrue(prompt.contains("\"districts\": [{\"name\",\"direction\""))
        assertTrue(prompt.contains("两两距 ≥ 0.06"))
        assertTrue(prompt.contains("新地点按【占地规模】给 size"))
        assertTrue(prompt.contains("【占地规模（size）】"))
    }

    @Test fun `incremental reply parses size on add and update and drops invalid values`() {
        val text = """
            {"add":[{"name":"小铺","type":"shop","size":"s","x":0.6,"y":0.7}],
             "update":[{"name":"家","size":"GIANT"},{"name":"公司","size":"l"}],
             "districts":[{"name":"江畔区","direction":"SE","places":["家"]}]}
        """.trimIndent()
        val result = WxMapGenerator.parseIncrementReply(text)!!
        assertEquals("S", result.add.single().size)
        assertEquals(null, result.update[0].size)
        assertEquals("L", result.update[1].size)
        assertEquals("SE", result.districts.single().direction)
    }
}
