package app.fluid.keyboard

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
class KeyboardImeInstrumentedTest {
    private val device: UiDevice
        get() = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())

    private inline fun withFluidIme(block: () -> Unit) {
        val component = "app.fluid.keyboard/.FluidKeyboardService"
        val previousIme = device.executeShellCommand(
            "settings get secure default_input_method",
        ).trim()
        try {
            device.executeShellCommand("ime enable $component")
            device.executeShellCommand("ime set $component")
            assertTrue(
                "Fluid Keyboard was not selected as the active IME",
                device.wait(
                    Until.hasObject(By.textContains("Fluid Keyboard")),
                    5_000,
                ) || device.executeShellCommand("settings get secure default_input_method")
                    .contains(component),
            )
            block()
        } finally {
            if (previousIme.isNotBlank() && previousIme != "null" && previousIme != component) {
                device.executeShellCommand("ime set $previousIme")
            } else {
                device.executeShellCommand("ime reset")
            }
            device.executeShellCommand("ime disable $component")
        }
    }

    @Test
    fun nativeImeComposesTextDeletesAndInvokesSearchEditorAction() = withFluidIme {
        ActivityScenario.launch(KeyboardActivity::class.java).use { scenario ->
            val editor = device.findObject(By.desc("Standard text input test field"))
            assertTrue("Standard test editor was not shown", editor != null)
            editor.click()

            assertTrue(
                "IME did not report its standard input surface",
                device.wait(
                    Until.hasObject(By.text("Fluid Keyboard · local text entry")),
                    10_000,
                ),
            )

            listOf("F", "l", "u", "i", "d").forEach { key ->
                val keyButton = device.wait(Until.findObject(By.text(key)), 5_000)
                assertTrue("IME key $key was not available", keyButton != null)
                keyButton.click()
            }

            assertTrue(
                "Composed text did not reach the editor",
                device.wait(
                    Until.hasObject(By.textContains("Fluid")),
                    5_000,
                ),
            )

            val delete = device.findObject(By.desc("Delete previous character"))
            assertTrue("Delete key was not exposed to accessibility", delete != null)
            delete.click()
            assertTrue(
                "Delete did not remove the final composing character",
                device.wait(Until.hasObject(By.textContains("Flui")), 5_000),
            )

            val search = device.wait(Until.findObject(By.desc("Editor action Search")), 5_000)
            assertTrue("Editor action key did not use the Search label", search != null)
            val actionBounds = search.visibleBounds
            assertTrue("Search action key had no visible tap target: $actionBounds", !actionBounds.isEmpty)
            device.click(actionBounds.centerX(), actionBounds.centerY())
            val clickReceived = device.wait(
                Until.hasObject(By.textContains("Fluid Keyboard · action key pressed")),
                2_000,
            )
            val dispatched = device.wait(
                Until.hasObject(By.textContains("Fluid Keyboard · dispatched Search")),
                5_000,
            )
            val noAction = device.wait(
                Until.hasObject(By.textContains("Fluid Keyboard · no editor action")),
                1_000,
            )
            val targetReceived = device.wait(
                Until.hasObject(By.textContains("Search editor action received")),
                5_000,
            )
            val fallbackReceived = device.wait(
                Until.hasObject(By.textContains("Enter fallback received")),
                1_000,
            )
            var statusValue = ""
            scenario.onActivity { activity ->
                statusValue = activity.status.text.toString()
            }
            assertEquals(
                "Search editor action should reach the focused EditText. " +
                    "IME diagnostics: clickReceived=$clickReceived, dispatched=$dispatched, noAction=$noAction, " +
                    "targetVisible=$targetReceived, fallbackVisible=$fallbackReceived",
                "Search editor action received (id=${android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH}).",
                statusValue,
            )
        }
    }

    @Test
    fun passwordEditorSwitchesImeToSensitiveMode() = withFluidIme {
        ActivityScenario.launch(KeyboardActivity::class.java).use {
            val password = device.findObject(By.desc("Sensitive password input test field"))
            assertTrue("Password test editor was not shown", password != null)
            password.click()

            assertTrue(
                "Password/sensitive editor state was not communicated by the IME",
                device.wait(
                    Until.hasObject(By.text("Sensitive field · learning and context disabled")),
                    10_000,
                ),
            )
        }
    }
}
