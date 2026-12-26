package app.tellev.ui

import androidx.test.platform.app.InstrumentationRegistry
import app.tellev.core.storage.AppPreferences
import app.tellev.ui.theme.ThemeAccent
import app.tellev.ui.theme.parseThemeAccent
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.UUID

class ThemePreferenceAndroidTest {
    @Test
    fun classicIsUsedOnlyWhenThereIsNoSavedChoice() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "theme-test-${UUID.randomUUID()}"
        try {
            val preferences = AppPreferences(context, name)
            assertEquals(ThemeAccent.Classic, parseThemeAccent(preferences.themeAccentName))
            for (accent in ThemeAccent.entries) {
                preferences.themeAccentName = accent.name
                assertEquals(accent, parseThemeAccent(AppPreferences(context, name).themeAccentName))
            }
        } finally {
            context.deleteSharedPreferences(name)
        }
    }
}
