package app.tellev.core.wechat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 位置声明提示词（正文尾部 / 分支尾部，2026-12-28 二期）：正文尾部的「此刻已知」名单
 * （未拉黑联系人 + 我）、出场过就写的措辞与段序；分支尾部个人 / 群聊两种范围与时间标签顺序。
 */
class WechatLocationPromptTest {

    private fun map() = WxMapData(
        id = "m1",
        worldName = "滨江市",
        places = listOf(
            WxPlace(id = "p1", name = "猫咖啡", type = "cafe"),
            WxPlace(id = "p2", name = "林雨的家", type = "home"),
        ),
    ).copy(myPlace = "猫咖啡")

    private fun data(
        contacts: List<WxContact> = listOf(
            WxContact(id = "c1", nickname = "林雨"),
            WxContact(id = "c2", nickname = "小周"),
            WxContact(id = "c3", nickname = "老王", blocked = true),
        ),
        mapData: WxMapData? = map(),
    ) = WechatData(
        userInfo = WxUserInfo(nickname = "阿测"),
        contacts = contacts,
        map = mapData,
        nowMillis = 1000L,
    )

    // ----------------------------------------------------------------------
    // storyTailSection（正文尾部）
    // ----------------------------------------------------------------------

    @Test fun `story tail lists every unblocked contact and me as known places`() {
        val tail = WechatLocationPrompt.storyTailSection(
            data(
                contacts = listOf(
                    WxContact(id = "c1", nickname = "林雨")
                        .copy(placeName = "林雨的家", placeSource = WechatLocationOps.SOURCE_STORY, placeSetAtMillis = 1000L),
                    WxContact(id = "c3", nickname = "老王", blocked = true),
                ),
            ),
        )!!
        // 拉黑的不出；未拉黑的每个一行；「我」照抄 myPlace。
        assertTrue(tail.contains("此刻已知："))
        assertTrue(tail.contains("我 在「猫咖啡」"))
        assertTrue(tail.contains("林雨 在「林雨的家」"))
        assertFalse(tail.contains("老王"))
    }

    @Test fun `story tail orders rules known list then dictionary`() {
        val tail = WechatLocationPrompt.storyTailSection(data())!!
        val idxRule = tail.indexOf("【位置声明】")
        val idxKnown = tail.indexOf("此刻已知：")
        val idxDict = tail.indexOf("【地点词典】")
        assertTrue(idxRule >= 0 && idxKnown > idxRule && idxDict > idxKnown)
        // 出场过就写（含中途离场），地点写正文结束时的位置。
        assertTrue(tail.contains("出场过"))
        assertTrue(tail.contains("中途离场"))
        assertTrue(tail.contains("结束时所在的地方"))
        assertTrue(tail.contains("一次都不能漏"))
    }

    @Test fun `story tail without a map is null`() {
        assertNull(WechatLocationPrompt.storyTailSection(data(mapData = null)))
        assertNull(WechatLocationPrompt.storyTailSection(data(mapData = WxMapData(id = "m", worldName = "空"))))
    }

    // ----------------------------------------------------------------------
    // branchTailSection（分支请求尾部）
    // ----------------------------------------------------------------------

    private fun branchMeta(kind: String, id: String) = WxBranchMeta(
        baseSessionId = "base",
        protagonistKind = kind,
        protagonistId = id,
        protagonistName = "林雨",
    )

    @Test fun `personal branch tail teaches protagonist and me only`() {
        val tail = WechatLocationPrompt.branchTailSection(
            data(), branchMeta(WX_BRANCH_PROTAGONIST_CONTACT, "c1"), "时间标签文本。",
        )!!
        assertTrue(tail.contains("「林雨=地点」"))
        assertTrue(tail.contains("「我=地点」"))
        // 名单只有主角 + 我；别的联系人不进名单。
        val known = tail.substringAfter("此刻已知：").substringBefore("。")
        assertTrue(known.contains("「林雨」"))
        assertFalse(known.contains("小周"))
        // 时间标签在最后：位置段 → 纪年说明 → 时间标签。
        assertTrue(tail.contains("【纪年】"))
        assertTrue(tail.indexOf("【地点词典】") < tail.indexOf("【纪年】"))
        assertTrue(tail.trimEnd().endsWith("时间标签文本。"))
    }

    @Test fun `group branch tail teaches group members and me`() {
        val groupData = WechatData(
            userInfo = WxUserInfo(nickname = "阿测"),
            contacts = listOf(WxContact(id = "c1", nickname = "林雨")),
            nearbyPeople = listOf(WxNearbyPerson(id = "n1", name = "阿远")),
            chats = listOf(
                WxChat(id = "g1", type = WX_CHAT_GROUP, groupName = "爬山群", memberIds = listOf("c1", "n1")),
            ),
            map = map(),
            nowMillis = 1000L,
        )
        val tail = WechatLocationPrompt.branchTailSection(
            groupData, branchMeta(WX_BRANCH_PROTAGONIST_GROUP, "g1"), "时间标签文本。",
        )!!
        assertTrue(tail.contains("群成员"))
        val known = tail.substringAfter("此刻已知：").substringBefore("。")
        assertTrue(known.contains("「林雨」"))
        assertTrue(known.contains("「阿远」"))
        assertTrue(tail.trimEnd().endsWith("时间标签文本。"))
    }

    @Test fun `branch tail without a dictionary still teaches the time tag`() {
        val noMap = WechatLocationPrompt.branchTailSection(
            data(mapData = null), branchMeta(WX_BRANCH_PROTAGONIST_CONTACT, "c1"), "时间标签文本。",
        )!!
        assertFalse(noMap.contains("<location>"))
        assertTrue(noMap.contains("【纪年】"))
        assertTrue(noMap.trimEnd().endsWith("时间标签文本。"))
        // 时间标签文本为空：时间部分还剩纪年说明（代码侧常量），照常返回。
        val noteOnly = WechatLocationPrompt.branchTailSection(
            data(mapData = null), branchMeta(WX_BRANCH_PROTAGONIST_CONTACT, "c1"), "",
        )!!
        assertEquals(WechatStoryBridge.ANCIENT_TIME_NOTE, noteOnly)
    }
}
