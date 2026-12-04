package app.fluid.keyboard

import android.content.Context
import android.content.res.Configuration
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class KeyboardThemeInstrumentedTest {
    private val baseContext: Context
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun lightAndDarkKeyboardPalettesKeepTextAndIconsContrasting() {
        val light = themedContext(Configuration.UI_MODE_NIGHT_NO)
        val dark = themedContext(Configuration.UI_MODE_NIGHT_YES)

        val lightKey = ContextCompat.getColor(light, R.color.keyboard_key_surface)
        val darkKey = ContextCompat.getColor(dark, R.color.keyboard_key_surface)
        assertNotEquals("Keyboard key surfaces should follow system light/dark mode", lightKey, darkKey)

        assertContrast(light, R.color.keyboard_foreground, R.color.keyboard_key_surface)
        assertContrast(light, R.color.keyboard_icon_foreground, R.color.keyboard_surface)
        assertContrast(light, R.color.keyboard_secondary_foreground, R.color.keyboard_surface)
        assertContrast(dark, R.color.keyboard_foreground, R.color.keyboard_key_surface)
        assertContrast(dark, R.color.keyboard_icon_foreground, R.color.keyboard_surface)
        assertContrast(dark, R.color.keyboard_secondary_foreground, R.color.keyboard_surface)
    }

    private fun themedContext(nightMode: Int): Context {
        val configuration = Configuration(baseContext.resources.configuration).apply {
            uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or nightMode
        }
        return baseContext.createConfigurationContext(configuration)
    }

    private fun assertContrast(context: Context, foregroundId: Int, backgroundId: Int) {
        val foreground = ContextCompat.getColor(context, foregroundId)
        val background = ContextCompat.getColor(context, backgroundId)
        val ratio = ColorUtils.calculateContrast(foreground, background)
        assertTrue("Foreground $foregroundId must contrast with $backgroundId (ratio=$ratio)", ratio >= 4.5)
    }
}
