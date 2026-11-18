package app.fluid.launcher

import android.content.Context
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LauncherSpacesInstrumentedTest {
    private val device: UiDevice
        get() = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())

    private fun resetLauncherData() {
        // Clearing the target package with "pm clear" can terminate the instrumentation process.
        // Reset only this app's private stores so test isolation does not kill the test runner.
        val targetContext = InstrumentationRegistry.getInstrumentation().targetContext
        targetContext.getSharedPreferences(
            "fluid_launcher_preferences",
            Context.MODE_PRIVATE,
        ).edit().clear().commit()
        targetContext.getSharedPreferences(
            "fluid_launcher_customization_v1",
            Context.MODE_PRIVATE,
        ).edit().clear().commit()
    }

    private fun searchField() =
        device.wait(Until.findObject(By.clazz("android.widget.EditText")), 8_000)

    @Test
    fun spacesKeepIndependentFiltersAndFavoritesAfterActivityRecreation() {
        resetLauncherData()
        ActivityScenario.launch(LauncherActivity::class.java).use { scenario ->
            device.wait(Until.findObject(By.text("+ Space")), 8_000).click()
            val name = device.wait(Until.findObject(By.desc("Create Space name")), 5_000)
            assertTrue("Space name editor was not exposed", name != null)
            name.click()
            device.executeShellCommand("input text Work")
            val create = device.wait(Until.findObject(By.text("Create")), 5_000)
            assertTrue("Create action stayed disabled after entering a valid name", create != null && create.isEnabled)
            // setText() does not consistently show the IME across emulator images. Only
            // dismiss it when its window is actually present; an unconditional Back can close
            // the dialog itself on images where the IME stayed hidden.
            val inputMethodState = device.executeShellCommand("dumpsys input_method")
            if (inputMethodState.contains("mInputShown=true") ||
                inputMethodState.contains("mShowRequested=true")
            ) {
                device.pressBack()
            }
            device.wait(Until.findObject(By.text("Create")), 5_000).click()

            assertTrue(
                "Space creation was rejected: " +
                    device.findObject(By.textContains("Choose a unique Space name"))?.text,
                device.wait(
                    Until.hasObject(By.text("Space created. Choose installed apps to add to it.")),
                    8_000,
                ),
            )
            assertTrue(
                "New Space was not selected or app management mode was not enabled",
                device.wait(Until.hasObject(By.text("Done choosing apps")), 8_000),
            )
            assertTrue(
                "Selected Space was not reflected in its search control",
                device.wait(Until.hasObject(By.text("Search Work")), 8_000),
            )
            val search = searchField()
            assertTrue("Search field was not available while managing a Space", search != null)
            search.setText("Fluid Core")
            val addToSpace = device.wait(
                Until.findObject(By.desc("Add Fluid Core to this Space")),
                20_000,
            )
            assertTrue("Space membership action was not available", addToSpace != null)
            addToSpace.click()
            search.setText("")
            device.findObject(By.text("Done choosing apps")).click()

            val addFavorite = device.wait(
                Until.findObject(By.desc("Add Fluid Core to favorites")),
                8_000,
            )
            assertTrue("Space-specific favorite action was not available", addFavorite != null)
            addFavorite.click()
            assertTrue(
                "Space favorite state was not applied",
                device.wait(Until.hasObject(By.desc("Remove Fluid Core from favorites")), 5_000),
            )

            scenario.recreate()
            val openWorkSpace = device.wait(Until.findObject(By.desc("Open Space Work")), 8_000)
            assertTrue("Space selector did not expose a unique Work action", openWorkSpace != null)
            openWorkSpace.click()
            assertTrue(
                "Work Space was not selected after Activity recreation",
                device.wait(Until.hasObject(By.desc("Space Work selected")), 5_000),
            )
            assertTrue(
                "Space was not restored after Activity recreation",
                device.wait(Until.hasObject(By.desc("Remove Fluid Core from favorites")), 8_000),
            )

            val showAllApps = device.wait(Until.findObject(By.desc("Show all apps")), 5_000)
            assertTrue("Global All apps selector was not exposed", showAllApps != null)
            showAllApps.click()
            assertTrue(
                "Global All apps view was not selected",
                device.wait(Until.hasObject(By.desc("All apps selected")), 5_000),
            )
            assertTrue(
                "Space favorites leaked into the global All apps favorites",
                !device.wait(Until.hasObject(By.text("Favorites")), 2_000),
            )
            val reopenWorkSpace = device.wait(Until.findObject(By.desc("Open Space Work")), 5_000)
            assertTrue("Work Space selector disappeared from All apps", reopenWorkSpace != null)
            reopenWorkSpace.click()
            assertTrue(
                "Space favorites were not isolated from the global app list",
                device.wait(Until.hasObject(By.text("Favorites")), 5_000),
            )
        }
    }

    @Test
    fun hiddenAppsAreExcludedFromNormalSearchAndCanBeRestoredExplicitly() {
        resetLauncherData()
        ActivityScenario.launch(LauncherActivity::class.java).use {
            val search = searchField()
            assertTrue("Search field was not available", search != null)
            search.setText("Fluid Core")

            val more = device.wait(
                Until.findObject(By.desc("More actions for Fluid Core")),
                8_000,
            )
            assertTrue("App action menu was not accessible", more != null)
            more.click()
            device.wait(Until.findObject(By.text("Hide app")), 5_000).click()

            assertTrue(
                "Hidden app remains in normal search results",
                !device.wait(Until.hasObject(By.desc("More actions for Fluid Core")), 2_000),
            )
            device.findObject(By.text("Hidden apps (1)")).click()
            val hiddenSearch = searchField()
            assertTrue("Hidden app search field was not available", hiddenSearch != null)
            hiddenSearch.setText("Fluid Core")
            assertTrue(
                "App did not appear in the explicit hidden-app manager",
                device.wait(Until.hasObject(By.desc("More actions for Fluid Core")), 8_000),
            )

            device.findObject(By.desc("More actions for Fluid Core")).click()
            device.wait(Until.findObject(By.text("Restore app")), 5_000).click()
            assertTrue(
                "Restored app remained in the hidden-app manager",
                !device.wait(Until.hasObject(By.desc("More actions for Fluid Core")), 2_000),
            )

            device.findObject(By.text("Done with hidden apps")).click()
            val normalSearch = searchField()
            assertTrue("Normal search field was not restored", normalSearch != null)
            normalSearch.setText("Fluid Core")
            assertTrue(
                "Restored app was not returned to normal search",
                device.wait(Until.hasObject(By.desc("More actions for Fluid Core")), 8_000),
            )
        }
    }

    @Test
    fun longPressOpensActionsWithoutLaunchingTheApp() {
        resetLauncherData()
        ActivityScenario.launch(LauncherActivity::class.java).use {
            val search = searchField()
            assertTrue("Search field was not available", search != null)
            search.setText("Fluid Core")
            val appActions = device.wait(
                Until.findObject(By.desc("App actions for Fluid Core")),
                8_000,
            )
            assertTrue("Fluid Core app action surface was not shown", appActions != null)

            appActions.longClick()
            assertTrue(
                "Long press did not expose the app action menu",
                device.wait(Until.hasObject(By.text("Hide app")), 5_000),
            )
            assertEquals(
                "Long press must not launch the selected app",
                "app.fluid.launcher",
                device.currentPackageName,
            )
        }
    }

    @Test
    fun gesturePreferencesPersistAndConfiguredSwipeActionExecutesInHeaderArea() {
        resetLauncherData()
        ActivityScenario.launch(LauncherActivity::class.java).use { scenario ->
            val settingsButton = device.wait(Until.findObject(By.text("Gestures")), 8_000)
            assertTrue("Gesture settings entry point was not visible", settingsButton != null)
            settingsButton.click()

            val swipeUpSetting = device.wait(Until.findObject(By.text("Swipe up: Focus search")), 5_000)
            assertTrue("Swipe-up setting was not available", swipeUpSetting != null)
            swipeUpSetting.click()

            val clearSearchOption = device.wait(Until.findObject(By.text("Clear search")), 5_000)
            assertTrue("Clear-search action was not offered", clearSearchOption != null)
            clearSearchOption.click()
            assertTrue(
                "Swipe-up gesture preference was not updated",
                device.wait(Until.hasObject(By.text("Swipe up: Clear search")), 5_000),
            )

            scenario.recreate()
            val restoredSettingsButton = device.wait(Until.findObject(By.text("Gestures")), 8_000)
            assertTrue("Gesture settings entry point was not restored", restoredSettingsButton != null)
            restoredSettingsButton.click()
            assertTrue(
                "Swipe preference did not survive Activity recreation",
                device.wait(Until.hasObject(By.text("Swipe up: Clear search")), 5_000),
            )

            val search = searchField()
            assertTrue("Search field was not available", search != null)
            search.setText("Fluid Core")
            // UiObject2.setText() does not guarantee the IME is visible. Pressing Back here can
            // therefore leave the activity instead of merely dismissing the keyboard.
            val gestureLabel = device.wait(Until.findObject(By.text("Swipe ↑ / ↓")), 8_000)
            assertTrue("Gesture surface was not visible", gestureLabel != null)
            val bounds = gestureLabel.visibleBounds
            device.swipe(
                bounds.centerX(),
                bounds.centerY() + 35,
                bounds.centerX(),
                bounds.centerY() - 130,
                12,
            )
            val clearedSearch = searchField()
            assertTrue(
                "Configured swipe-up action did not clear local search",
                clearedSearch != null && clearedSearch.text.isNullOrEmpty(),
            )
        }
    }
}
