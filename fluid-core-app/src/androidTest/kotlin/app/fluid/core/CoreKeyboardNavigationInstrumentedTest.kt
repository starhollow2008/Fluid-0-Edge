package app.fluid.core

import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CoreKeyboardNavigationInstrumentedTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val device get() = UiDevice.getInstance(instrumentation)

    @Test
    fun coreDashboardOpensKeyboardOwnedSettingsWithoutMergingPackages() {
        ActivityScenario.launch(CoreStatusActivity::class.java).use {
            val entry = device.wait(Until.findObject(By.desc("Open Fluid Keyboard settings")), 5_000)
            assertNotNull("Fluid Core did not expose a Keyboard settings entry", entry)
            entry.click()

            assertTrue(
                "Fluid Keyboard settings did not open from the Core dashboard",
                device.wait(Until.hasObject(By.text("Keyboard settings")), 5_000),
            )
            assertEquals("Keyboard settings must remain in the Keyboard package", "app.fluid.keyboard", device.currentPackageName)
        }
    }
}
