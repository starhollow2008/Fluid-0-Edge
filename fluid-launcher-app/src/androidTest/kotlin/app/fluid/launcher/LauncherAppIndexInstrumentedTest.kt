package app.fluid.launcher

import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LauncherAppIndexInstrumentedTest {
    private val device: UiDevice
        get() = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())

    @Test
    fun coreAppCanBeFoundFavoritedAndRestoredAfterActivityRecreation() {
        ActivityScenario.launch(LauncherActivity::class.java).use { scenario ->
            assertTrue(
                "Launcher search field was not exposed",
                device.wait(Until.hasObject(By.text("Search apps")), 8_000),
            )
            val search = device.wait(
                Until.findObject(By.clazz("android.widget.EditText")),
                8_000,
            )
            assertTrue("Search field was not editable", search != null)
            search.setText("Fluid Core")

            assertTrue(
                "Installed Fluid Core app was not returned by the package inventory",
                device.wait(Until.hasObject(By.text("Fluid Core")), 8_000),
            )
            val favorite = device.wait(
                Until.findObject(By.desc("Add Fluid Core to favorites")),
                5_000,
            )
            assertTrue("Favorite action was not exposed", favorite != null)
            favorite.click()

            assertTrue(
                "Favorite section did not appear after favoriting an app",
                device.wait(Until.hasObject(By.text("Favorites")), 5_000),
            )

            // Recreate the Activity to exercise the persistent store reload path.
            scenario.recreate()
            assertTrue(
                "Favorite was not restored from private preferences after Activity recreation",
                device.wait(
                    Until.hasObject(By.desc("Remove Fluid Core from favorites")),
                    10_000,
                ),
            )
        }
    }

    @Test
    fun localSearchOffersHomeSettingsActionWithoutNetworkOrCoreCalls() {
        ActivityScenario.launch(LauncherActivity::class.java).use {
            val search = device.wait(
                Until.findObject(By.clazz("android.widget.EditText")),
                8_000,
            )
            assertTrue("Search field was not editable", search != null)
            search.setText("home settings")

            assertTrue(
                "Deterministic Home settings action was not included in local search",
                device.wait(Until.hasObject(By.text("Launcher setting · Android system")), 8_000),
            )
        }
    }
}
