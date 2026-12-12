package app.tellev.core.wechat

import app.tellev.core.model.Persona
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PersonaDiffersFromPhoneTest {

    private fun data(nickname: String, description: String, sourceId: String?) = WechatData(
        userInfo = WxUserInfo(nickname = nickname, description = description),
        personaSourceId = sourceId,
    )

    @Test fun `跟随过的同一身份且内容未变不算不一致`() {
        val persona = Persona(id = "p1", name = "zyy", description = "程序员")
        assertFalse(data(nickname = "zyy", description = "程序员", sourceId = "p1").personaDiffersFromPhone(persona))
        // 没有正文身份可比，谈不上不一致。
        assertFalse(data(nickname = "zyy", description = "程序员", sourceId = "p1").personaDiffersFromPhone(null))
    }

    @Test fun `换人（id 不同）算不一致`() {
        val persona = Persona(id = "p2", name = "zyy", description = "程序员")
        assertTrue(data(nickname = "zyy", description = "程序员", sourceId = "p1").personaDiffersFromPhone(persona))
        // 从未跟随过任何身份（sourceId 为 null）。
        assertTrue(data(nickname = "zyy", description = "程序员", sourceId = null).personaDiffersFromPhone(persona))
    }

    @Test fun `改名或改描述后算不一致`() {
        val data = data(nickname = "zyy", description = "程序员", sourceId = "p1")
        assertTrue(data.personaDiffersFromPhone(Persona(id = "p1", name = "zzyy", description = "程序员")))
        assertTrue(data.personaDiffersFromPhone(Persona(id = "p1", name = "zyy", description = "外卖员")))
    }

    @Test fun `微信里手改过昵称或描述也算不一致`() {
        val persona = Persona(id = "p1", name = "zyy", description = "程序员")
        assertTrue(data(nickname = "手改的昵称", description = "程序员", sourceId = "p1").personaDiffersFromPhone(persona))
        assertTrue(data(nickname = "zyy", description = "手改的描述", sourceId = "p1").personaDiffersFromPhone(persona))
    }
}
