package app.tellev.ui

import android.content.res.Configuration
import android.os.LocaleList
import androidx.test.platform.app.InstrumentationRegistry
import app.tellev.R
import org.junit.Assert.assertEquals
import org.junit.Test

class LocaleResourcesTest {
    @Test fun appAndMaterialResourcesKeepTheirOwnLanguageFallbacks() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val cases = mapOf(
            "zh-CN" to ("我知道了" to "对话框"),
            "zh-TW" to ("我知道了" to "對話方塊"),
            "zh-HK" to ("我知道了" to "對話框"),
            "en-US" to ("Got it" to "Dialog"),
            "en-GB" to ("Got it" to "Dialogue"),
            "ja" to ("OK" to "ダイアログ"),
            "ko" to ("알겠습니다" to "대화상자"),
            "fr" to ("我知道了" to "Dialog"),
        )
        for ((tag, expected) in cases) {
            val localized = context.createConfigurationContext(Configuration().apply {
                setLocales(LocaleList.forLanguageTags(tag))
            })
            assertEquals(tag, expected.first, localized.getString(R.string.nav_got_it))
            val dialog = localized.resources.getIdentifier("m3c_dialog", "string", context.packageName)
            assertEquals(tag, expected.second, localized.getString(dialog))
        }
    }
}
