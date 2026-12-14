package app.tellev

import android.content.Intent
import androidx.activity.compose.setContent
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.test.platform.app.InstrumentationRegistry
import app.tellev.core.prompt.TokenBudget
import app.tellev.core.wechat.WechatData
import app.tellev.core.wechat.WechatPromptKit
import app.tellev.core.wechat.WechatSettings
import app.tellev.core.wechat.WxMomentPost
import app.tellev.feature.wechat.rememberStoryInjectionTokens
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class WechatInjectionPreviewTest {
    @Test fun onlyChangingMomentsInvalidatesTheDisplayedEstimate() {
        val i = InstrumentationRegistry.getInstrumentation()
        check(i.targetContext.packageName.endsWith(".mvuvalidation"))
        val activity = i.startActivitySync(Intent(i.targetContext, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val settings = WechatSettings(storyInjectMaxMoments = 3)
        val data = WechatData(moments = (1..12).map { WxMomentPost("$it", it, "", "post".repeat(it * 10)) })
        val rules = "{{wxMoments}}"
        fun direct(limit: Int) = TokenBudget.estimateTokens(
            requireNotNull(WechatPromptKit.storyEntryContent(rules, data, 200, limit)),
        )
        val budget = direct(1)
        assertTrue(direct(10) > budget)
        val input = mutableStateOf("1")
        val rendered = LinkedBlockingQueue<Pair<String, Int>>()
        try {
            i.runOnMainSync {
                activity.setContent {
                    val text = input.value
                    val tokens = rememberStoryInjectionTokens(data, rules, "200", text, settings)
                    SideEffect { rendered.offer(text to tokens) }
                }
            }
            for ((text, limit) in listOf("1" to 1, "10" to 10, "1" to 1, "" to 3, "0" to 1, "999" to 200)) {
                i.runOnMainSync { input.value = text }
                var result: Pair<String, Int>
                do {
                    result = requireNotNull(rendered.poll(10, TimeUnit.SECONDS))
                } while (result.first != text)
                assertEquals("limit=$text", direct(limit), result.second)
                assertEquals(direct(limit) > budget, result.second > budget)
            }
        } finally {
            i.runOnMainSync { activity.finish() }
        }
    }
}
