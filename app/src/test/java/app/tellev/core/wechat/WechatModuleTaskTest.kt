package app.tellev.core.wechat

import app.tellev.core.wechat.map.WxMapGenerator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 模块任务契约（V2 docs/WECHAT_NEARBY_V2_DESIGN.md §2.2 / §2.5）：各调用取对材料、
 * 材料文本拼装、模块任务声明尾注原文。
 */
class WechatModuleTaskTest {

    @Test fun `map init and full share the widest material set`() {
        val full = moduleTaskMaterials(WxModuleTaskKinds.MAP_FULL)
        assertEquals(moduleTaskMaterials(WxModuleTaskKinds.MAP_INIT), full)
        for (key in listOf(
            WxModuleMaterials.CHARACTER, WxModuleMaterials.WORLD_BOOK, WxModuleMaterials.STORY,
            WxModuleMaterials.CHATS, WxModuleMaterials.CONTACTS,
            WxModuleMaterials.NEARBY, WxModuleMaterials.FEED, WxModuleMaterials.ME,
        )) {
            assertTrue(key, key in full)
        }
    }

    @Test fun `incremental map does not read chats nearby or feed`() {
        val inc = moduleTaskMaterials(WxModuleTaskKinds.MAP_INC)
        assertEquals(
            setOf(WxModuleMaterials.CHARACTER, WxModuleMaterials.WORLD_BOOK, WxModuleMaterials.STORY, WxModuleMaterials.CONTACTS),
            inc,
        )
    }

    @Test fun `mood refresh reads chats feed me and optionally world book but no contacts`() {
        val mood = moduleTaskMaterials(WxModuleTaskKinds.MOOD_REFRESH)
        assertTrue(WxModuleMaterials.FEED in mood)
        assertTrue(WxModuleMaterials.ME in mood)
        // 刷新范围含已转正联系人，聊天记录要跟（他们的对话就在 mainChats 里）。
        assertTrue(WxModuleMaterials.CHATS in mood)
        // 世界书可开（refreshContext 默认关；开着走微信世界书设置渠道），联系人名单不进。
        assertTrue(WxModuleMaterials.WORLD_BOOK in mood)
        assertFalse(WxModuleMaterials.CONTACTS in mood)
        assertFalse(WxModuleMaterials.NEARBY in mood)
    }

    @Test fun `nearby batch no longer carries the nearby people material`() {
        // 防扎堆 / 防撞身份由提示词的「同一地点已有谁」（本地构建）承担，材料没有消费方。
        val batch = moduleTaskMaterials(WxModuleTaskKinds.NEARBY_BATCH)
        assertFalse(WxModuleMaterials.NEARBY in batch)
        assertTrue(WxModuleMaterials.CONTACTS in batch)
        // 地图类仍然要它（全量重生成要重排所有人的保底作息）。
        assertTrue(WxModuleMaterials.NEARBY in moduleTaskMaterials(WxModuleTaskKinds.MAP_FULL))
    }

    @Test fun `book scan reads character story and me`() {
        assertEquals(
            setOf(WxModuleMaterials.CHARACTER, WxModuleMaterials.STORY, WxModuleMaterials.ME),
            moduleTaskMaterials(WxModuleTaskKinds.BOOK_SCAN),
        )
    }

    @Test fun `generation and refresh read separate nearby configs`() {
        // 2026-12-25 拆分：生成新人（含敲门裁决）读 nearbyContext，刷新心情独享 refreshContext
        // （聊天记录默认开 / 世界书默认关）。BOOK_SCAN 不走任何配置（collectModuleContext 跳过裁剪）。
        val settings = WechatSettings(
            mapContext = WxModuleContextSettings(),
            nearbyContext = WxModuleContextSettings(chats = true, feed = false),
            refreshContext = WxModuleContextSettings(chats = false, worldBook = false),
        )
        assertEquals(settings.nearbyContext, moduleContextSettings(WxModuleTaskKinds.NEARBY_BATCH, settings))
        assertEquals(settings.nearbyContext, moduleContextSettings(WxModuleTaskKinds.VERDICT, settings))
        assertEquals(settings.refreshContext, moduleContextSettings(WxModuleTaskKinds.MOOD_REFRESH, settings))
        assertEquals(settings.mapContext, moduleContextSettings(WxModuleTaskKinds.MAP_INC, settings))
    }

    @Test fun `refresh context defaults carry chat on and world book off`() {
        val defaults = WechatSettings()
        assertEquals(true, defaults.refreshContext.chats)
        assertEquals(false, defaults.refreshContext.worldBook)
        assertEquals(false, defaults.nearbyContext.chats)
        assertEquals(true, defaults.nearbyContext.feed)
    }

    @Test fun `feed family materials drop contacts and nearby lines`() {
        // 2026-12-25 拍板 #7：可发帖的人 = 附近的人 + 联系人，名单行是任务输入恒注，
        // 不再注通用的联系人 / 附近材料段；刷新动态带聊天记录（feedContext.chats 管总开关）。
        for (kind in listOf(WxModuleTaskKinds.FEED, WxModuleTaskKinds.RECRUIT)) {
            val m = moduleTaskMaterials(kind)
            assertTrue(kind, WxModuleMaterials.CHATS in m)
            assertTrue(kind, WxModuleMaterials.FEED in m)
            assertFalse(kind, WxModuleMaterials.CONTACTS in m)
            assertFalse(kind, WxModuleMaterials.NEARBY in m)
        }
        // 开场类只带背景四件套；评论回复不带「我」。
        for (kind in listOf(WxModuleTaskKinds.ACTIVITY_GROUP_OPENING, WxModuleTaskKinds.ACTIVITY_ENCOUNTER)) {
            assertEquals(
                kind,
                setOf(WxModuleMaterials.CHARACTER, WxModuleMaterials.WORLD_BOOK, WxModuleMaterials.STORY, WxModuleMaterials.ME),
                moduleTaskMaterials(kind),
            )
        }
        assertEquals(
            setOf(WxModuleMaterials.CHARACTER, WxModuleMaterials.WORLD_BOOK, WxModuleMaterials.STORY),
            moduleTaskMaterials(WxModuleTaskKinds.FEED_INTERACTIONS),
        )
    }

    @Test fun `feed and activity group calls read their own context configs`() {
        val settings = WechatSettings()
        // 动态族（刷新 / 召集 / 评论回复）读 feedContext：聊天记录默认关（公开墙不外泄私聊）。
        for (kind in listOf(WxModuleTaskKinds.FEED, WxModuleTaskKinds.RECRUIT, WxModuleTaskKinds.FEED_INTERACTIONS)) {
            assertEquals(kind, settings.feedContext, moduleContextSettings(kind, settings))
        }
        // 活动群族（建群开场 / 去现场偶遇）读 activityGroupContext：聊天记录开、我关。
        for (kind in listOf(WxModuleTaskKinds.ACTIVITY_GROUP_OPENING, WxModuleTaskKinds.ACTIVITY_ENCOUNTER)) {
            assertEquals(kind, settings.activityGroupContext, moduleContextSettings(kind, settings))
        }
        assertEquals(false, settings.feedContext.chats)
        assertEquals(true, settings.activityGroupContext.chats)
        assertEquals(false, settings.activityGroupContext.me)
    }

    @Test fun `task tail has a non json variant for the opening calls`() {
        // 2026-12-25 拍板 #4：开场类不是 JSON 输出，末条不带「只输出一个 JSON 对象」。
        val tail = wxModuleTaskTail("【输出要求】名字: 内容", jsonOnly = false)
        assertTrue(tail.contains("【输出要求】名字: 内容"))
        assertFalse(tail.contains("只输出一个 JSON 对象"))
        assertTrue(tail.endsWith("按上面规定的格式直接输出，前后不要任何其他文字。"))
        // 默认（JSON 任务）仍是原收口句。
        assertTrue(wxModuleTaskTail("规则").endsWith("只输出一个 JSON 对象，前后不要任何其他文字。"))
    }

    @Test fun `context toText skips empty sections and uses the section headers`() {
        val ctx = WxModuleContext(character = "角色卡正文", contacts = "- 林夏，身份：店员")
        val text = ctx.toText(WxModuleMaterials.ALL)
        assertTrue(text.contains("【世界观（角色卡）】"))
        assertTrue(text.contains("角色卡正文"))
        assertTrue(text.contains("【微信联系人】"))
        assertTrue(text.contains("- 林夏，身份：店员"))
        // 空 section 不出标题。
        assertFalse(text.contains("【世界书设定】"))
        assertFalse(text.contains("【微信聊天记录】"))
    }

    @Test fun `module task head and tail keep the design wording verbatim`() {
        // 首条（设计 §6.5 定稿）：【本轮说明】开头，带任务定位，声明以【任务要求】为准。
        val head = wxModulePromptHead(WxModuleTaskKinds.MAP_INIT)
        assertTrue(head.startsWith("【本轮说明】这是一次微信后台的系统任务，不是角色扮演对话"))
        assertTrue(head.contains("本轮要做的是：为微信地图规划一份地点词典（世界名 + 地点列表）。"))
        assertTrue(head.contains("都是供这次任务使用的参考材料"))
        assertTrue(head.contains("一切以它为准"))
        // 每个任务有自己的定位。
        assertEquals("判断是否通过这位陌生人的好友申请", wxModuleTaskPositioning(WxModuleTaskKinds.VERDICT))
        assertEquals("刷新附近的人的心情与近况，并给出本时段的同城氛围事件", wxModuleTaskPositioning(WxModuleTaskKinds.MOOD_REFRESH))
        // 末条（设计 §6.5 定稿）：【任务要求】+ 压制声明 + 规则正文 + JSON 纪律收口。
        val tail = wxModuleTaskTail("【任务】示例规则\n【输出】示例协议")
        assertTrue(tail.startsWith("【任务要求】请只依据上面的参考材料完成下面的任务。"))
        assertTrue(tail.contains("对本任务一律不适用；不要输出角色台词，不要解释。"))
        assertTrue(tail.contains("【任务】示例规则"))
        assertTrue(tail.endsWith("只输出一个 JSON 对象，前后不要任何其他文字。"))
        // materials 段固定以【参考材料】开头；全空块返回空串。
        assertEquals("【参考材料】\n\n【世界观（角色卡）】\n卡文", wxModuleMaterials("【世界观（角色卡）】\n卡文", "", " "))
        assertEquals("", wxModuleMaterials("", " "))
        // 三段拼回一个字符串（普通路径 system 的形状）：空段跳过。
        assertEquals("h\n\nm\n\nt", WxModulePrompt(head = "h", materials = "m", task = "t").joined())
        assertEquals("h\n\nt", WxModulePrompt(head = "h", materials = "", task = "t").joined())
    }

    @Test fun `module prompts are three way with head first materials middle and task last`() {
        // 普通路径 system = joined()（设计 §6.3）：以 head 开头、materials（【参考材料】起）
        // 在中间、task 收尾。各任务逐一验。
        val mapPrompt = WxMapGenerator.buildInitPrompt(
            WxMapGenerator.WxMapInitInput(context = WxModuleContext(character = "角色卡正文", me = "阿澈")),
        )
        val incPrompt = WxMapGenerator.buildIncrementalPrompt(WxModuleContext(), listOf("○新地名｜other｜｜｜无坐标｜"), "反馈")
        val fullPrompt = WxMapGenerator.buildFullPrompt(WxMapGenerator.WxMapInitInput(existingPlaces = listOf(WxPlace(name = "家"))))
        val batchPrompt = WechatNearbyGenerator.buildBatchPrompt(
            WechatNearbyGenerator.Inputs(segmentKey = "20261222#evening"), 5, emptySet(),
            materials = "\n【微信联系人】\n- 林夏",
        )
        val moodPrompt = WechatNearbyGenerator.buildMoodRefreshPrompt(
            WechatNearbyGenerator.Inputs(segmentKey = "20261222#evening"),
            stale = listOf(WechatNearbyGenerator.StalePerson(id = "n1", name = "林夏")),
        )
        val scanPrompt = WechatNearbyScan.buildPrompt(
            bookName = "书", entries = listOf(WechatNearbyScan.ScanEntry(entryId = "e1", name = "林雨", content = "正文")),
        )
        val verdictPrompt = WechatGreetingOps.buildFriendRequestPrompt(
            person = WxNearbyPerson(id = "n1", name = "林雨"), profileText = "档案", verifyText = "在吗",
            placeName = "猫咖啡", data = WechatData(), nowMillis = 1_760_000_000_000L,
        )
        for (pair in listOf(
            WxModuleTaskKinds.MAP_INIT to mapPrompt,
            WxModuleTaskKinds.MAP_FULL to fullPrompt,
            WxModuleTaskKinds.MAP_INC to incPrompt,
            WxModuleTaskKinds.NEARBY_BATCH to batchPrompt,
            WxModuleTaskKinds.MOOD_REFRESH to moodPrompt,
            WxModuleTaskKinds.BOOK_SCAN to scanPrompt,
            WxModuleTaskKinds.VERDICT to verdictPrompt,
        )) {
            val (kind, prompt) = pair
            val joined = prompt.joined()
            // head 开头（含该任务的定位句）。
            assertTrue(kind, joined.startsWith(wxModulePromptHead(kind)))
            assertTrue(kind, joined.contains(wxModuleTaskPositioning(kind)))
            // materials（【参考材料】行）在中间，task 在末尾收口。
            val matStart = joined.indexOf(WX_MODULE_MATERIALS_HEADER)
            val taskStart = joined.lastIndexOf(prompt.task.trim().take(12))
            assertTrue(kind, matStart > 0)
            assertTrue(kind, prompt.task.isNotBlank())
            assertTrue(kind, taskStart > matStart)
            assertTrue(kind, joined.trimEnd().endsWith(prompt.task.trimEnd()))
            // head 里不再有旧尾注的措辞；task 里没有【参考材料】行。
            assertFalse(kind, joined.contains("【本轮任务声明】"))
        }
    }

    @Test fun `strip world scripts removes ejs blocks and keeps plain text`() {
        // 各变体开闭记号都剥。
        assertEquals(
            "开头结尾",
            WechatPromptKit.stripWorldScripts("开头<%_ const a = 1 _%><%= a %><%- x -%><%# 注释 %><%%>结尾"),
        )
        // 常规 <% %>。
        assertEquals("只剩文字", WechatPromptKit.stripWorldScripts("<% if (x) { %>只剩文字<% } %>"))
        // 跨行块。
        assertEquals("文字", WechatPromptKit.stripWorldScripts("文字<%\n多行脚本\n%>"))
        // 纯脚本条目返回空串；{{宏}} 不受影响。
        assertEquals("", WechatPromptKit.stripWorldScripts("<%= render_something() %>"))
        assertEquals("", WechatPromptKit.stripWorldScripts("   "))
        assertEquals("你好{{user}}", WechatPromptKit.stripWorldScripts("你好{{user}}"))
    }

    @Test fun `module world book route covers materials config and strip combinations`() {
        // 含世界书材料的 kind × 模块页开关 × 去脚本开关 → NONE / TEXT / ENGINE 全组合。
        val withBook = WxModuleTaskKinds.MAP_FULL
        val on = WxModuleContextSettings() // 全开默认
        val bookOff = WxModuleContextSettings(worldBook = false)
        assertEquals(WxWorldBookRoute.TEXT, moduleWorldBookRoute(withBook, WechatSettings(worldBookStripScripts = true), on))
        assertEquals(WxWorldBookRoute.ENGINE, moduleWorldBookRoute(withBook, WechatSettings(worldBookStripScripts = false), on))
        assertEquals(WxWorldBookRoute.NONE, moduleWorldBookRoute(withBook, WechatSettings(), bookOff))
        // 材料表不含世界书的 kind 恒 NONE（开关开也一样）：VERDICT 只有 ME。
        assertEquals(WxWorldBookRoute.NONE, moduleWorldBookRoute(WxModuleTaskKinds.VERDICT, WechatSettings(), on))
        assertEquals(WxWorldBookRoute.NONE, moduleWorldBookRoute(WxModuleTaskKinds.VERDICT, WechatSettings(), bookOff))
        // BOOK_SCAN / STORY_BRANCH_SUMMARY 材料表没有 WORLD_BOOK，同样恒 NONE。
        assertEquals(WxWorldBookRoute.NONE, moduleWorldBookRoute(WxModuleTaskKinds.BOOK_SCAN, WechatSettings(), on))
        assertEquals(WxWorldBookRoute.NONE, moduleWorldBookRoute(WxModuleTaskKinds.STORY_BRANCH_SUMMARY, WechatSettings(), on))
        // MOOD_REFRESH 含世界书、refreshContext 默认关世界书 → NONE；开着按去脚本分流。
        assertEquals(WxWorldBookRoute.NONE, moduleWorldBookRoute(WxModuleTaskKinds.MOOD_REFRESH, WechatSettings(), WechatSettings().refreshContext))
        assertEquals(
            WxWorldBookRoute.ENGINE,
            moduleWorldBookRoute(
                WxModuleTaskKinds.MOOD_REFRESH,
                WechatSettings(worldBookStripScripts = false),
                WechatSettings().refreshContext.copy(worldBook = true),
            ),
        )
    }

    @Test fun `chat world book route gates the activity group switch only`() {
        // 非活动群（null）：只按去脚本开关分流。
        assertEquals(WxWorldBookRoute.TEXT, chatWorldBookRoute(WechatSettings(worldBookStripScripts = true), null))
        assertEquals(WxWorldBookRoute.ENGINE, chatWorldBookRoute(WechatSettings(worldBookStripScripts = false), null))
        // 活动群世界书开关开：与非活动群同款。
        assertEquals(WxWorldBookRoute.TEXT, chatWorldBookRoute(WechatSettings(worldBookStripScripts = true), true))
        assertEquals(WxWorldBookRoute.ENGINE, chatWorldBookRoute(WechatSettings(worldBookStripScripts = false), true))
        // 活动群开关关：文字和引擎都不带。
        assertEquals(WxWorldBookRoute.NONE, chatWorldBookRoute(WechatSettings(worldBookStripScripts = true), false))
        assertEquals(WxWorldBookRoute.NONE, chatWorldBookRoute(WechatSettings(worldBookStripScripts = false), false))
    }
}
