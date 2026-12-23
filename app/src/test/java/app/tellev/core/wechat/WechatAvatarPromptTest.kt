package app.tellev.core.wechat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WechatAvatarPromptTest {

    // ----------------------------------------------------------------------
    // parseAvatarPrompts
    // ----------------------------------------------------------------------

    @Test fun `parses one block per contact`() {
        val reply = """
            好的，以下是为各位联系人生成的头像提示词：
            [avatar=林芝夏]1girl, long hair[/avatar]
            [avatar=江棠]short hair, glasses[/avatar]
        """.trimIndent()
        val parsed = WechatReplyParser.parseAvatarPrompts(reply)
        assertEquals(listOf("林芝夏", "江棠"), parsed.map { it.nickname })
        assertEquals("1girl, long hair", parsed[0].prompt)
        assertEquals("short hair, glasses", parsed[1].prompt)
    }

    @Test fun `a missing close tag keeps the rest until the next block`() {
        val reply = "[avatar=A]alpha tags[/avatar]\n[avatar=B]beta tags"
        val parsed = WechatReplyParser.parseAvatarPrompts(reply)
        assertEquals(2, parsed.size)
        assertEquals("alpha tags", parsed[0].prompt)
        assertEquals("beta tags", parsed[1].prompt)
    }

    @Test fun `empty names and prompts are dropped and duplicates keep the first`() {
        val reply = "[avatar= ]blank name[/avatar] [avatar=A]first[/avatar] [avatar=A]second[/avatar] [avatar=C][/avatar]"
        val parsed = WechatReplyParser.parseAvatarPrompts(reply)
        assertEquals(listOf("A"), parsed.map { it.nickname })
        assertEquals("first", parsed[0].prompt)
    }

    @Test fun `prompts spanning multiple lines survive`() {
        val reply = "[avatar=A]\n1girl,\nlong hair\n[/avatar]"
        assertEquals("1girl,\nlong hair", WechatReplyParser.parseAvatarPrompts(reply).single().prompt)
    }

    // ----------------------------------------------------------------------
    // buildAvatarPromptSystemPrompt + avatarFormatRule
    // ----------------------------------------------------------------------

    private val settings = WechatSettings()

    @Test fun `system prompt carries slot rules wording rule contacts and backgrounds`() {
        val contacts = listOf(
            WxContact(id = "林芝夏", nickname = "林芝夏", gender = WX_GENDER_FEMALE, relation = "邻居", persona = "温柔的插画师"),
        )
        val prompt = WechatPromptKit.buildAvatarPromptSystemPrompt(
            settings = settings,
            userName = "zyy",
            contacts = contacts,
            cardDescriptions = mapOf("林芝夏" to "a painter"),
            worldText = "WORLD",
            storyContext = "STORY",
            characterContext = "BACKGROUND",
        )
        // 槽位文案进请求（{{user}} 宏已展开）；逐字比对展开后的开头。
        assertTrue(prompt.contains("你要为 zyy 的微信联系人生成头像"))
        assertTrue(prompt.contains(WechatPromptKit.avatarFormatRule(settings.avatarPromptFormat)))
        assertTrue(prompt.contains("【联系人】"))
        assertTrue(prompt.contains("- 林芝夏"))
        assertTrue(prompt.contains("性别 女"))
        assertTrue(prompt.contains("与 zyy 的关系：邻居"))
        assertTrue(prompt.contains("人设：温柔的插画师"))
        assertTrue(prompt.contains("角色卡描述：a painter"))
        assertTrue(prompt.contains("【剧情背景】\nBACKGROUND"))
        assertTrue(prompt.contains("【最近剧情】\nSTORY"))
        assertTrue(prompt.contains("【世界设定】\nWORLD"))
    }

    @Test fun `the three wording rules differ and unknown formats read as tags`() {
        val zh = WechatPromptKit.avatarFormatRule(WX_AVATAR_FORMAT_ZH)
        val en = WechatPromptKit.avatarFormatRule(WX_AVATAR_FORMAT_EN)
        val tags = WechatPromptKit.avatarFormatRule(WX_AVATAR_FORMAT_TAGS)
        assertTrue(zh.contains("中文"))
        assertTrue(en.contains("英文"))
        assertTrue(tags.contains("danbooru"))
        assertEquals(tags, WechatPromptKit.avatarFormatRule("bogus"))
    }

    @Test fun `the age rule caps prompts at thirty`() {
        val prompt = WechatPromptKit.initialContactAvatarPrompt()
        assertTrue(prompt.contains("25~30"))
    }

    @Test fun `poses ride per contact and add the framing rule`() {
        val contacts = listOf(
            WxContact(id = "a", nickname = "A", avatarPoseIndex = 0),
            WxContact(id = "b", nickname = "B", avatarPoseIndex = 1),
            WxContact(id = "c", nickname = "C", avatarPoseIndex = -1),
        )
        val poses = contacts.associate { it.id to WechatPromptKit.avatarPose(it.avatarPoseIndex).instruction }
        // 取模轮换：0=正面近景，1=侧面近景，-1 回绕到末位=侧面半身。
        assertEquals("正面近景特写，人物正对镜头", poses["a"])
        assertEquals("侧面近景特写，侧脸朝向镜头", poses["b"])
        assertEquals("侧面半身像，腰部以上，身体侧向镜头", poses["c"])
        val prompt = WechatPromptKit.buildAvatarPromptSystemPrompt(
            settings = settings,
            userName = "zyy",
            contacts = contacts,
            poses = poses,
        )
        assertTrue(prompt.contains("【镜头】"))
        assertTrue(prompt.contains("本次的镜头用：正面近景特写，人物正对镜头"))
        assertTrue(prompt.contains("本次的镜头用：侧面近景特写，侧脸朝向镜头"))
        assertTrue(prompt.contains("本次的镜头用：侧面半身像，腰部以上，身体侧向镜头"))
        // 不带 poses（资料页单发）：没有镜头段。
        val plain = WechatPromptKit.buildAvatarPromptSystemPrompt(settings = settings, userName = "zyy", contacts = contacts)
        assertTrue(!plain.contains("【镜头】"))
    }
}
