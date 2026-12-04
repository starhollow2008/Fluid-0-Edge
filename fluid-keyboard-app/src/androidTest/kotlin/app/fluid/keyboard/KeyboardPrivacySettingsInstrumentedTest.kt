package app.fluid.keyboard

import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class KeyboardPrivacySettingsInstrumentedTest {
    private val instrumentation
        get() = InstrumentationRegistry.getInstrumentation()

    private val device: UiDevice
        get() = UiDevice.getInstance(instrumentation)

    private val store: KeyboardLearningStore
        get() = SharedPreferencesKeyboardLearningStore(instrumentation.targetContext)

    @Test
    fun userCanEnableInspectRemoveAndClearLearnedWords() {
        store.clear()
        store.setEnabled(false)
        try {
            ActivityScenario.launch(KeyboardPrivacySettingsActivity::class.java).use { scenario ->
                val learning = device.wait(
                    Until.findObject(By.desc("Enable personal word learning")),
                    5_000,
                )
                assertTrue("Personal learning control was not exposed", learning != null)
                assertFalse("Personal learning must default to off", learning.isChecked)

                val switchBounds = learning.visibleBounds
                assertTrue("Personal learning switch had no tap bounds: $switchBounds", !switchBounds.isEmpty)
                device.click(switchBounds.centerX(), switchBounds.centerY())
                val enableDeadline = System.currentTimeMillis() + 3_000
                while (!store.isEnabled() && System.currentTimeMillis() < enableDeadline) {
                    android.os.SystemClock.sleep(50)
                }
                assertTrue(
                    "Turning the control on did not enable learning (checked=${learning.isChecked})",
                    store.isEnabled(),
                )

                assertTrue("An enabled lexicon did not accept an explicit word", store.remember("fluid", sensitiveEditor = false))
                assertTrue("A repeated word was not confirmed", store.remember("fluid", sensitiveEditor = false))
                scenario.recreate()
                assertTrue(
                    "Learned vocabulary could not be inspected",
                    device.wait(Until.hasObject(By.textContains("fluid")), 5_000),
                )

                val remove = device.wait(
                    Until.findObject(By.desc("Remove learned word fluid")),
                    5_000,
                )
                assertTrue("Individual word removal control was missing", remove != null)
                remove.click()
                // Verify through the settings UI itself. The instrumentation process can
                // hold a separate SharedPreferences cache from the Activity process.
                scenario.recreate()
                assertTrue(
                    "Individual word removal did not update the visible lexicon",
                    device.wait(Until.hasObject(By.text("No learned words.")), 5_000),
                )

                assertTrue(store.remember("launcher", sensitiveEditor = false))
                scenario.recreate()
                val clear = device.wait(Until.findObject(By.desc("Clear all learned words")), 5_000)
                assertTrue("Clear-all control was missing", clear != null)
                clear.click()
                val confirm = device.wait(Until.findObject(By.desc("Confirm clear learned words")), 5_000)
                assertTrue("Clear confirmation was not shown", confirm != null)
                confirm.click()
                assertTrue(
                    "Clear-all did not remove the stored lexicon",
                    device.wait(Until.hasObject(By.text("No learned words.")), 5_000) &&
                        store.list().isEmpty(),
                )

                val refreshedSwitch = device.findObject(By.desc("Enable personal word learning"))
                assertTrue("Learning switch disappeared after clearing", refreshedSwitch != null)
                refreshedSwitch.click()
                assertFalse("Turning learning off did not persist", store.isEnabled())

            }
        } finally {
            store.clear()
            store.setEnabled(false)
        }
    }
}
