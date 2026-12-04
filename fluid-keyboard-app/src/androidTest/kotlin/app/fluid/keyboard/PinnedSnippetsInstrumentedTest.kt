package app.fluid.keyboard

import android.content.ClipData
import android.content.ClipboardManager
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
class PinnedSnippetsInstrumentedTest {
    private val instrumentation
        get() = InstrumentationRegistry.getInstrumentation()

    private val device: UiDevice
        get() = UiDevice.getInstance(instrumentation)

    private fun clearPins() {
        val store = SharedPreferencesPinnedSnippetStore(instrumentation.targetContext)
        store.list().forEach { store.remove(it.id) }
    }

    private fun setClipboard(text: String) {
        instrumentation.targetContext
            .getSystemService(ClipboardManager::class.java)
            .setPrimaryClip(ClipData.newPlainText("Fluid test", text))
    }

    @Test
    fun explicitClipboardPinCanBeRenamedAndRemoved() {
        clearPins()
        val clipboardText = "Pinned from clipboard"
        setClipboard(clipboardText)

        ActivityScenario.launch(PinnedSnippetsActivity::class.java).use { scenario ->
            val pin = device.wait(
                Until.findObject(By.desc("Explicitly pin current clipboard text")),
                5_000,
            )
            assertTrue("Explicit pin action was not available", pin != null)
            pin.click()

            assertTrue(
                "Clipboard text was not pinned after the explicit action",
                device.wait(Until.hasObject(By.text(clipboardText)), 5_000),
            )

            val rename = device.wait(
                Until.findObject(By.desc("Rename pinned snippet " + clipboardText)),
                5_000,
            )
            assertTrue("Rename action was not available", rename != null)
            rename.click()

            val title = device.wait(Until.findObject(By.hint("Snippet title")), 5_000)
            assertTrue("Snippet title editor was not shown", title != null)
            title.click()
            title.setText("Renamed pin")
            // The editor belongs to the dialog window, not the Activity window. A single Back
            // press dismisses the IME while leaving the rename dialog open on API 35 as well.
            device.pressBack()
            assertTrue(
                "Rename dialog was dismissed while hiding the editor IME",
                device.wait(Until.hasObject(By.text("Rename snippet")), 5_000),
            )
            assertTrue("Snippet title editor did not retain the entered title", title.text == "Renamed pin")
            val save = device.wait(Until.findObject(By.desc("Save pinned snippet")), 5_000)
            assertTrue("Save action was not available in the rename dialog", save != null)
            save.click()
            assertTrue(
                "Rename dialog remained open after saving",
                device.wait(Until.gone(By.text("Rename snippet")), 5_000),
            )

            val store = SharedPreferencesPinnedSnippetStore(instrumentation.targetContext)
            val renameDeadline = android.os.SystemClock.uptimeMillis() + 5_000
            var renamed = store.list().any { it.title == "Renamed pin" && it.text == clipboardText }
            while (!renamed && android.os.SystemClock.uptimeMillis() < renameDeadline) {
                android.os.SystemClock.sleep(50)
                renamed = store.list().any { it.title == "Renamed pin" && it.text == clipboardText }
            }
            assertTrue("Renamed title was not persisted in the app-private store", renamed)
            assertTrue(
                "Renamed snippet card was not refreshed",
                device.wait(Until.hasObject(By.desc("Pinned snippet Renamed pin")), 5_000),
            )

            val remove = device.wait(
                Until.findObject(By.desc("Remove pinned snippet Renamed pin")),
                5_000,
            )
            assertTrue("Remove action was not available", remove != null)
            remove.click()
            val confirmRemove = device.wait(Until.findObject(By.desc("Confirm remove pinned snippet")), 5_000)
            assertTrue("Remove confirmation action was not shown", confirmRemove != null)
            confirmRemove.click()

            assertTrue(
                "Removed pin remained visible",
                device.wait(Until.hasObject(By.text("No pinned snippets yet.")), 5_000),
            )
        }
    }

    @Test
    fun clipboardIsNotPinnedUntilTheExplicitActionIsTapped() {
        clearPins()
        setClipboard("Must not be collected in the background")

        ActivityScenario.launch(PinnedSnippetsActivity::class.java).use {
            assertTrue(
                "Launching the manager must not automatically pin clipboard data",
                device.wait(Until.hasObject(By.text("No pinned snippets yet.")), 5_000),
            )
            assertTrue(
                "No content was persisted without an explicit action",
                SharedPreferencesPinnedSnippetStore(instrumentation.targetContext).list().isEmpty(),
            )
        }
    }

    @Test
    fun emptyClipboardDoesNotCreateAnEmptyPinnedEntry() {
        clearPins()
        setClipboard("")

        ActivityScenario.launch(PinnedSnippetsActivity::class.java).use {
            device.findObject(By.desc("Explicitly pin current clipboard text")).click()
            assertTrue(
                "Empty clipboard content created a pin",
                device.wait(Until.hasObject(By.text("No pinned snippets yet.")), 5_000),
            )
            assertTrue(
                "Empty clipboard content was persisted",
                SharedPreferencesPinnedSnippetStore(instrumentation.targetContext).list().isEmpty(),
            )
        }
    }
}
