package app.fluid.keyboard

import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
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
    private val emojiRecentsStore: EmojiRecentsStore
        get() = SharedPreferencesEmojiRecentsStore(instrumentation.targetContext)

    @Test
    fun emojiRecentsAreOptInAndClearedWhenDisabled() {
        emojiRecentsStore.setEnabled(false)
        try {
            ActivityScenario.launch(KeyboardPrivacySettingsActivity::class.java).use { scenario ->
                device.swipe(360, 1400, 360, 420, 20)
                val recents = device.wait(Until.findObject(By.desc("Enable emoji recents")), 5_000)
                assertTrue("Emoji recents control was not exposed", recents != null)
                assertFalse("Emoji recents must default to off", recents.isChecked)

                val bounds = recents.visibleBounds
                device.click(bounds.centerX(), bounds.centerY())
                val enableDeadline = System.currentTimeMillis() + 3_000
                while (!emojiRecentsStore.isEnabled() && System.currentTimeMillis() < enableDeadline) {
                    android.os.SystemClock.sleep(50)
                }
                assertTrue("Emoji recents did not enable", emojiRecentsStore.isEnabled())
                assertTrue("Enabled emoji recents did not save an item", emojiRecentsStore.add("🙂"))
                assertEquals(listOf("🙂"), emojiRecentsStore.list())

                scenario.recreate()
                device.swipe(360, 1400, 360, 420, 20)
                val persisted = device.wait(Until.findObject(By.desc("Enable emoji recents")), 5_000)
                assertTrue("Emoji recents switch disappeared after recreation", persisted != null)
                assertTrue("Emoji recents setting did not persist", persisted.isChecked)

                val persistedBounds = persisted.visibleBounds
                device.click(persistedBounds.centerX(), persistedBounds.centerY())
                val disableDeadline = System.currentTimeMillis() + 3_000
                while (emojiRecentsStore.isEnabled() && System.currentTimeMillis() < disableDeadline) {
                    android.os.SystemClock.sleep(50)
                }
                assertFalse("Turning emoji recents off did not persist", emojiRecentsStore.isEnabled())
                val clearDeadline = System.currentTimeMillis() + 3_000
                while (emojiRecentsStore.list().isNotEmpty() && System.currentTimeMillis() < clearDeadline) {
                    android.os.SystemClock.sleep(50)
                }
                assertTrue("Turning emoji recents off did not clear saved items", emojiRecentsStore.list().isEmpty())
            }
        } finally {
            emojiRecentsStore.setEnabled(false)
        }
    }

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
                assertTrue(
                    "Individual word removal did not update the visible lexicon",
                    device.wait(Until.hasObject(By.text("No learned words.")), 3_000),
                )

                assertTrue(store.remember("launcher", sensitiveEditor = false))
                assertTrue(store.remember("launcher", sensitiveEditor = false))
                scenario.recreate()
                val clear = device.wait(Until.findObject(By.desc("Clear all learned words")), 5_000)
                assertTrue("Clear-all control was missing", clear != null)
                clear.click()
                val confirm = device.wait(Until.findObject(By.desc("Confirm clear learned words")), 5_000)
                assertTrue("Clear confirmation was not shown", confirm != null)
                confirm.click()
                assertTrue(
                    "Clear-all did not remove the visible lexicon",
                    device.wait(Until.hasObject(By.text("No learned words.")), 5_000),
                )

                val refreshedSwitch = device.findObject(By.desc("Enable personal word learning"))
                assertTrue("Learning switch disappeared after clearing", refreshedSwitch != null)
                refreshedSwitch.click()
                scenario.recreate()
                val persistedSwitch = device.findObject(By.desc("Enable personal word learning"))
                assertTrue("Learning switch disappeared after recreation", persistedSwitch != null)
                assertFalse("Turning learning off did not persist", persistedSwitch.isChecked)

            }
        } finally {
            store.clear()
            store.setEnabled(false)
        }
    }
}
