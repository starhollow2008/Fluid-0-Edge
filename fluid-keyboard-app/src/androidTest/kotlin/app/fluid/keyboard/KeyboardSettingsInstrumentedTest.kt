package app.fluid.keyboard

import android.content.ComponentName
import android.content.pm.PackageManager
import android.view.inputmethod.InputMethodManager
import android.view.View
import android.view.ViewGroup
import android.widget.Switch
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class KeyboardSettingsInstrumentedTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val device get() = UiDevice.getInstance(instrumentation)
    private val packageManager get() = context.packageManager
    private val launcherComponent get() = ComponentName(context, "${context.packageName}.KeyboardLauncher")

    private fun findSwitch(view: View): Switch? {
        if (view is Switch && view.contentDescription == "Show Fluid Keyboard launcher entry") {
            return view
        }
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) {
                findSwitch(view.getChildAt(index))?.let { return it }
            }
        }
        return null
    }

    @Test
    fun keyboardAppEntryOpensUnifiedSettingsHome() {
        ActivityScenario.launch(KeyboardActivity::class.java).use {
            val settings = device.wait(Until.findObject(By.desc("Open Fluid Keyboard settings")), 5_000)
            assertNotNull("Keyboard app entry did not expose its settings destination", settings)
            settings.click()
            assertTrue(
                "Keyboard settings home did not open from the app entry",
                device.wait(Until.hasObject(By.text("Keyboard settings")), 5_000),
            )
        }
    }

    @Test
    fun launcherEntryCanBeHiddenAndRestoredWithoutDisablingIme() {
        packageManager.setComponentEnabledSetting(
            launcherComponent,
            PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
            PackageManager.DONT_KILL_APP,
        )
        try {
            ActivityScenario.launch(KeyboardSettingsActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    val scroll = activity.window.decorView.findViewById<View>(android.R.id.content)
                    assertNotNull("Settings home did not provide a content surface", scroll)
                    val visibility = findSwitch(activity.window.decorView)
                    assertNotNull("Launcher visibility control was not shown", visibility)
                    assertTrue("Launcher entry should be visible on first install", visibility!!.isChecked)
                    visibility.performClick()
                }
                val hiddenDeadline = System.currentTimeMillis() + 3_000
                while (
                    packageManager.getComponentEnabledSetting(launcherComponent) !=
                        PackageManager.COMPONENT_ENABLED_STATE_DISABLED &&
                    System.currentTimeMillis() < hiddenDeadline
                ) {
                    android.os.SystemClock.sleep(50)
                }
                assertTrue(
                    "Hiding the app entry did not remove its launcher intent",
                    packageManager.getComponentEnabledSetting(launcherComponent) ==
                        PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                )
                assertNotEquals(
                    "Hiding the launcher alias must not disable its target activity",
                    PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                    packageManager.getComponentEnabledSetting(
                        ComponentName(context, KeyboardActivity::class.java),
                    ),
                )
                assertNotNull(
                    "The IME service must remain installed in Android's input-method list",
                    context.getSystemService(InputMethodManager::class.java)
                        ?.inputMethodList?.firstOrNull { it.packageName == context.packageName },
                )
                assertNotEquals(
                    "The IME service component must remain enabled",
                    PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                    packageManager.getComponentEnabledSetting(
                        ComponentName(context, FluidKeyboardService::class.java),
                    ),
                )

                scenario.onActivity { activity ->
                    val hiddenSwitch = findSwitch(activity.window.decorView)
                    assertNotNull("Launcher visibility control disappeared after hiding the entry", hiddenSwitch)
                    assertTrue("Launcher visibility switch did not reflect the hidden state", !hiddenSwitch!!.isChecked)
                    hiddenSwitch.performClick()
                }
                val restoredDeadline = System.currentTimeMillis() + 3_000
                while (
                    packageManager.getComponentEnabledSetting(launcherComponent) ==
                        PackageManager.COMPONENT_ENABLED_STATE_DISABLED &&
                    System.currentTimeMillis() < restoredDeadline
                ) {
                    android.os.SystemClock.sleep(50)
                }
                assertNotEquals(
                    "Restoring the switch did not restore its launcher intent",
                    PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                    packageManager.getComponentEnabledSetting(launcherComponent),
                )
            }
            assertNotEquals(
                "Restored Keyboard launcher entry is not discoverable",
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                packageManager.getComponentEnabledSetting(launcherComponent),
            )
        } finally {
            packageManager.setComponentEnabledSetting(
                launcherComponent,
                PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
                PackageManager.DONT_KILL_APP,
            )
        }
    }

    @Test
    fun settingsHomeKeepsPersonalizationAndPinnedManagementReachable() {
        ActivityScenario.launch(KeyboardSettingsActivity::class.java).use {
            val scroll = device.wait(Until.findObject(By.scrollable(true)), 5_000)
            assertNotNull("Settings home did not provide a scrollable navigation surface", scroll)
            scroll.scroll(Direction.DOWN, 0.45f)

            val personalization = device.wait(
                Until.findObject(By.desc("Open personalization and privacy settings")),
                5_000,
            )
            assertNotNull("Personalization settings were not reachable from the hub", personalization)
            personalization.click()
            assertTrue(
                "Personalization screen did not open",
                device.wait(Until.hasObject(By.desc("Enable personal word learning")), 5_000),
            )
            device.pressBack()

            device.findObject(By.scrollable(true)).scroll(Direction.DOWN, 0.45f)
            val snippets = device.wait(Until.findObject(By.desc("Manage pinned snippets")), 5_000)
            assertNotNull("Pinned snippet management was not reachable from the hub", snippets)
            snippets.click()
            assertTrue(
                "Pinned snippet screen did not open",
                device.wait(Until.hasObject(By.text("Pinned snippets")), 5_000),
            )
        }
    }
}
