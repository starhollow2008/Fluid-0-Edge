package app.fluid.keyboard

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.text.InputType
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class KeyboardImeInstrumentedTest {
    private val device: UiDevice
        get() = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())

    private fun waitUntil(timeoutMs: Long, condition: () -> Boolean): Boolean {
        val deadline = android.os.SystemClock.uptimeMillis() + timeoutMs
        while (android.os.SystemClock.uptimeMillis() < deadline) {
            if (condition()) return true
            android.os.SystemClock.sleep(50)
        }
        return condition()
    }

    private fun clickFresh(description: String) {
        repeat(5) {
            val target = device.wait(Until.findObject(By.desc(description)), 1_000)
            if (target != null) {
                try {
                    target.click()
                    return
                } catch (_: androidx.test.uiautomator.StaleObjectException) {
                    android.os.SystemClock.sleep(50)
                }
            }
        }
        throw AssertionError("Could not click refreshed accessibility target: $description")
    }

    private inline fun withFluidIme(block: () -> Unit) {
        val component = "app.fluid.keyboard/.FluidKeyboardService"
        val previousIme = device.executeShellCommand(
            "settings get secure default_input_method",
        ).trim()
        val wasEnabled = device.executeShellCommand("ime list -s")
            .lineSequence()
            .any { it.trim() == component }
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
            if (previousIme.isNotBlank() && previousIme != "null") {
                device.executeShellCommand("ime set $previousIme")
            } else {
                device.executeShellCommand("ime reset")
            }
            if (!wasEnabled && previousIme != component) {
                device.executeShellCommand("ime disable $component")
            }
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
                    Until.hasObject(By.desc("Fluid Keyboard input privacy: normal")),
                    10_000,
                ),
            )

            assertTrue("Clipboard toolbar control was missing", device.findObject(By.desc("Open clipboard")) != null)
            assertTrue("Dictation toolbar control was missing", device.findObject(By.desc("Start dictation")) != null)
            assertTrue(
                "Context key was missing",
                device.findObject(By.desc("Tap to open emoji; hold and slide to choose emoji, settings, or language")) != null,
            )
            assertTrue("Suggestion strip was missing", device.findObject(By.desc("Typing suggestions")) != null)

            listOf("F", "l", "u", "i", "d").forEach { key ->
                val keyButton = device.wait(Until.findObject(By.desc(key.lowercase())), 5_000)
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
            val targetReceived = device.wait(
                Until.hasObject(By.textContains("Search editor action received")),
                5_000,
            )
            var statusValue = ""
            scenario.onActivity { activity ->
                statusValue = activity.status.text.toString()
            }
            assertTrue("Search editor action callback was not observed", targetReceived)
            assertEquals(
                "Search editor action should reach the focused EditText.",
                "Search editor action received (id=${android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH}).",
                statusValue,
            )
        }
    }

    @Test
    fun sentenceCapitalizationDoesNotUppercaseEveryWordAndResumesAfterNewline() = withFluidIme {
        ActivityScenario.launch(KeyboardActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContentView(EditText(activity).apply {
                    inputType = InputType.TYPE_CLASS_TEXT or
                        InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or
                        InputType.TYPE_TEXT_FLAG_MULTI_LINE
                    setSingleLine(false)
                    imeOptions = EditorInfo.IME_ACTION_NONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI
                    minLines = 2
                    contentDescription = "Multiline capitalization test field"
                })
            }
            val editor = device.wait(Until.findObject(By.desc("Multiline capitalization test field")), 5_000)
            assertTrue("Multiline test editor was not shown", editor != null)
            editor.click()
            assertTrue(
                "Fluid Keyboard did not appear for the multiline capitalization test",
                device.wait(Until.hasObject(By.desc("Fluid Keyboard input privacy: normal")), 10_000),
            )

            listOf("h", "i").forEach { key ->
                device.wait(Until.findObject(By.desc(key)), 5_000).click()
            }
            device.wait(Until.findObject(By.desc("Space")), 5_000).click()
            device.wait(Until.findObject(By.desc("w")), 5_000).click()
            val enter = device.wait(Until.findObject(By.desc("Editor action Enter")), 5_000)
            assertTrue("Multiline editor did not expose its Enter key", enter != null)
            enter.click()
            device.wait(Until.findObject(By.desc("n")), 5_000).click()

            assertEquals(
                "Sentence capitalization should not uppercase words after spaces, but should resume after a newline.",
                "Hi w\nN",
                device.findObject(By.desc("Multiline capitalization test field")).text,
            )
        }
    }

    @Test
    fun wordCapitalizationFollowsTheFocusedEditorsMode() = withFluidIme {
        ActivityScenario.launch(KeyboardActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContentView(EditText(activity).apply {
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
                    setSingleLine(false)
                    imeOptions = EditorInfo.IME_ACTION_NONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI
                    contentDescription = "Word capitalization test field"
                })
            }
            val editor = device.wait(Until.findObject(By.desc("Word capitalization test field")), 5_000)
            assertTrue("Word capitalization editor was not shown", editor != null)
            editor.click()
            assertTrue(
                "Fluid Keyboard did not appear for word capitalization testing",
                device.wait(Until.hasObject(By.desc("Fluid Keyboard input privacy: normal")), 10_000),
            )
            device.wait(Until.findObject(By.desc("h")), 5_000).click()
            device.wait(Until.findObject(By.desc("Space")), 5_000).click()
            device.wait(Until.findObject(By.desc("w")), 5_000).click()
            assertEquals("Word capitalization should follow the editor's CAP_WORDS flag.", "H W", editor.text)
        }
    }

    @Test
    fun explicitShiftAndShiftLockWorkWithoutEditorCapitalizationFlags() = withFluidIme {
        ActivityScenario.launch(KeyboardActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContentView(EditText(activity).apply {
                    inputType = InputType.TYPE_CLASS_TEXT
                    setSingleLine(true)
                    imeOptions = EditorInfo.IME_ACTION_NONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI
                    contentDescription = "Manual shift test field"
                })
            }
            val editor = device.wait(Until.findObject(By.desc("Manual shift test field")), 5_000)
            assertTrue("Manual Shift editor was not shown", editor != null)
            editor.click()
            assertTrue(
                "Fluid Keyboard did not appear for manual Shift testing",
                device.wait(Until.hasObject(By.desc("Fluid Keyboard input privacy: normal")), 10_000),
            )
            val shift = device.wait(Until.findObject(By.desc("Toggle uppercase")), 5_000)
            assertTrue("Shift key was missing", shift != null)
            shift.click()
            device.wait(Until.findObject(By.desc("a")), 5_000).click()
            device.wait(Until.findObject(By.desc("b")), 5_000).click()
            assertEquals("One-shot Shift should affect only the next character.", "Ab", editor.text)

            shift.longClick()
            device.wait(Until.findObject(By.desc("c")), 5_000).click()
            device.wait(Until.findObject(By.desc("d")), 5_000).click()
            assertEquals("Shift Lock should keep subsequent characters uppercase.", "AbCD", editor.text)
            shift.longClick()
            device.wait(Until.findObject(By.desc("e")), 5_000).click()
            assertEquals("Unlocking Shift should return to lowercase when the editor has no caps flags.", "AbCDe", editor.text)
        }
    }

    @Test
    fun backspaceDeletesSelectedTextAndRepeatsWhileHeld() = withFluidIme {
        ActivityScenario.launch(KeyboardActivity::class.java).use {
            val editor = device.wait(
                Until.findObject(By.desc("Standard text input test field")),
                5_000,
            )
            assertTrue("Standard test editor was not shown", editor != null)
            editor.click()
            assertTrue(
                "Fluid Keyboard did not appear before the backspace test",
                device.wait(Until.hasObject(By.desc("Fluid Keyboard input privacy: normal")), 10_000),
            )

            listOf("F", "l", "u", "i", "d").forEach { key ->
                device.wait(Until.findObject(By.desc(key.lowercase())), 5_000).click()
            }
            device.findObject(
                By.desc("Select word; double-tap to select from start; hold to select all"),
            ).click()
            // The single-tap selection gesture intentionally waits out the platform
            // double-tap window before confirming the word selection.
            android.os.SystemClock.sleep(android.view.ViewConfiguration.getDoubleTapTimeout().toLong() + 50L)
            val delete = device.wait(Until.findObject(By.desc("Delete previous character")), 5_000)
            assertTrue("Backspace key was not available", delete != null)
            delete.click()
            assertTrue(
                "Backspace did not delete the active editor selection: ${editor.text}",
                editor.text.isNullOrEmpty() || editor.text == "Type here to try Fluid Keyboard",
            )

            listOf("t", "e", "s", "t").forEach { key ->
                device.wait(Until.findObject(By.desc(key.lowercase())), 5_000).click()
            }
            delete.longClick()
            assertTrue(
                "Holding Backspace did not repeat deletion: ${editor.text}",
                editor.text.isNullOrEmpty() || editor.text == "Type here to try Fluid Keyboard",
            )
        }
    }


    @Test
    fun spaceCommitsComposingWordAndNumberRowInsertsDigits() = withFluidIme {
        ActivityScenario.launch(KeyboardActivity::class.java).use {
            val editorDescription = "Standard text input test field"
            val editor = device.findObject(By.desc(editorDescription))
            assertTrue("Standard test editor was not shown", editor != null)
            editor.click()
            assertTrue(
                "Fluid Keyboard did not appear before the space test",
                device.wait(Until.hasObject(By.desc("Fluid Keyboard input privacy: normal")), 10_000),
            )

            listOf("F", "l", "u", "i", "d").forEach { key ->
                val keyButton = device.wait(Until.findObject(By.desc(key.lowercase())), 5_000)
                assertTrue("IME key $key was not available", keyButton != null)
                keyButton.click()
            }

            val space = device.wait(Until.findObject(By.desc("Space")), 5_000)
            assertTrue("Space key was not exposed", space != null)
            space.click()

            val seven = device.wait(Until.findObject(By.desc("7")), 5_000)
            assertTrue("Number row key 7 was not exposed", seven != null)
            seven.click()

            space.click()
            space.click()

            val typedText = device.findObject(By.desc(editorDescription)).text.orEmpty()
            assertEquals(
                "Space must preserve the composing word and append one separator each time.",
                "Fluid 7  ",
                typedText,
            )
        }
    }

    @Test
    fun contextKeyTapOpensEmojiPanelImmediately() = withFluidIme {
        ActivityScenario.launch(KeyboardActivity::class.java).use {
            val editor = device.wait(Until.findObject(By.desc("Standard text input test field")), 5_000)
            assertTrue("Standard test editor was not shown", editor != null)
            editor.click()

            val context = device.wait(
                Until.findObject(By.desc("Tap to open emoji; hold and slide to choose emoji, settings, or language")),
                5_000,
            )
            assertTrue("Context key was not available", context != null)
            context.click()

            assertTrue(
                "A normal tap on the context key should open the emoji panel directly",
                device.wait(Until.hasObject(By.desc("Search emoji")), 3_000),
            )
            assertTrue(
                "Emoji grid was not populated after a direct context-key tap",
                device.wait(Until.hasObject(By.descContains("Emoji grid containing")), 3_000),
            )
        }
    }

    @Test
    fun keyboardKeyTouchDelegateExtendsBeyondVisibleKeycap() = withFluidIme {
        ActivityScenario.launch(KeyboardActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContentView(EditText(activity).apply {
                    inputType = InputType.TYPE_CLASS_TEXT
                    setSingleLine(true)
                    imeOptions = EditorInfo.IME_ACTION_NONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI
                    contentDescription = "Touch target test field"
                })
            }
            val editor = device.wait(Until.findObject(By.desc("Touch target test field")), 5_000)
            assertTrue("Touch target editor was not shown", editor != null)
            editor.click()

            val key = device.wait(Until.findObject(By.desc("a")), 5_000)
            assertTrue("Letter key a was not shown", key != null)
            val density = InstrumentationRegistry.getInstrumentation().targetContext.resources.displayMetrics.density
            val outsideVisibleInset = (2 * density).toInt().coerceAtLeast(1)
            val bounds = key.visibleBounds
            device.click(bounds.left - outsideVisibleInset, bounds.centerY())

            assertEquals(
                "Touching the expanded hit area just outside the visible keycap should still type the key",
                "a",
                device.findObject(By.desc("Touch target test field")).text,
            )
        }
    }

    @Test
    fun contextKeyHoldSlideReleaseOpensEmojiPicker() = withFluidIme {
        ActivityScenario.launch(KeyboardActivity::class.java).use {
            val editor = device.wait(
                Until.findObject(By.desc("Standard text input test field")),
                5_000,
            )
            assertTrue("Standard test editor was not shown", editor != null)
            editor.click()

            val space = device.wait(Until.findObject(By.desc("Space")), 5_000)
            val context = device.wait(
                Until.findObject(By.desc("Tap to open emoji; hold and slide to choose emoji, settings, or language")),
                5_000,
            )
            assertTrue("Space key was missing", space != null)
            assertTrue("Context key was missing", context != null)
            assertTrue(
                "Context key must remain to the left of Space in the letter layout",
                context.visibleBounds.centerX() < space.visibleBounds.centerX(),
            )
            assertTrue(
                "Space key should be substantially wider than a navigation key",
                space.visibleBounds.width() > device.findObject(By.desc("Move cursor right; hold to insert period")).visibleBounds.width() * 2,
            )
            assertTrue("Space key should not display a text label", space.text.isNullOrEmpty())
            val select = device.findObject(By.desc("Select word; double-tap to select from start; hold to select all"))
            assertTrue("Selection/copy control was missing", select != null)
            assertTrue(
                "Clipboard control should follow the selection/copy control",
                device.findObject(By.desc("Open clipboard")).visibleBounds.centerX() > select.visibleBounds.centerX(),
            )

            val contextBounds = context.visibleBounds
            device.swipe(
                contextBounds.centerX(), contextBounds.centerY(),
                contextBounds.centerX() - 140, contextBounds.centerY(), 140,
            )
            assertTrue("Emoji panel did not show its search field", device.wait(Until.hasObject(By.desc("Search emoji")), 3_000))
            assertTrue("Smileys category SVG control was missing", device.wait(Until.hasObject(By.desc("Smileys emoji")), 3_000))
            assertTrue("People category SVG control was missing", device.findObject(By.desc("People emoji")) != null)
            assertTrue("Emoji recents category was missing", device.findObject(By.desc("Recently used emoji")) != null)
            val categoryBar = device.findObject(By.desc("Emoji categories"))
            assertTrue("Emoji category bar was missing", categoryBar != null)
            val categoryBounds = categoryBar.visibleBounds
            device.swipe(categoryBounds.right - 12, categoryBounds.centerY(), categoryBounds.left + 12, categoryBounds.centerY(), 18)
            assertTrue("Travel category SVG control was missing after scrolling", device.wait(Until.hasObject(By.desc("Travel emoji")), 3_000))
            val scrolledBounds = categoryBar.visibleBounds
            device.swipe(scrolledBounds.right - 12, scrolledBounds.centerY(), scrolledBounds.left + 12, scrolledBounds.centerY(), 18)
            assertTrue("Flags category SVG control was missing after scrolling", device.wait(Until.hasObject(By.desc("Flags emoji")), 3_000))
            val emoji = device.wait(Until.findObject(By.desc("Insert emoji")), 3_000)
            assertTrue("Emoji grid did not offer emoji insertion", emoji != null)
            assertTrue(
                "Emoji inventory did not load the complete Unicode 18.0 dataset",
                device.findObject(By.desc("Emoji grid containing 3963 emoji options")) != null,
            )
            val emojiBounds = emoji.visibleBounds
            assertTrue("Emoji cell had no visible tap bounds", !emojiBounds.isEmpty)
            device.click(emojiBounds.centerX(), emojiBounds.centerY())
            assertTrue(
                "Selecting an emoji did not return to the keyboard",
                device.wait(Until.hasObject(By.desc("Space")), 3_000),
            )

            val symbols = device.findObject(By.desc("Switch to numbers and symbols"))
            assertTrue("Numbers/symbols toggle was missing", symbols != null)
            symbols.click()
            assertTrue("Symbol page did not expose @", device.wait(Until.hasObject(By.text("@")), 3_000))
            assertTrue("Symbol page did not expose ABC return key", device.findObject(By.text("ABC")) != null)
            val symbolContext = device.findObject(
                By.desc("Tap to open emoji; hold and slide to choose emoji, settings, or language"),
            )
            val symbolSpace = device.findObject(By.desc("Space"))
            assertTrue("Context key must remain to the left of Space in symbols mode", symbolContext != null && symbolSpace != null && symbolContext.visibleBounds.centerX() < symbolSpace.visibleBounds.centerX())
            assertTrue("Comma should not be a permanently visible symbol key", device.findObject(By.text(",")) == null)
            assertTrue("Period should not be a permanently visible symbol key", device.findObject(By.text(".")) == null)
            device.findObject(By.text("ABC")).click()
            assertTrue(
                "ABC did not restore the letter layout",
                device.wait(Until.hasObject(By.text("Q")), 3_000) ||
                    device.wait(Until.hasObject(By.text("q")), 3_000),
            )
            // Reacquire the context key after the emoji/symbol panels rebuild the keyboard view.
            val restoredContext = device.wait(
                Until.findObject(By.desc("Tap to open emoji; hold and slide to choose emoji, settings, or language")),
                3_000,
            )
            assertTrue("Context key was not restored after closing its panel", restoredContext != null)
            // Slide to the leftmost SVG option (Emojis) and release to activate it.
            val restoredContextBounds = restoredContext.visibleBounds
            device.swipe(
                restoredContextBounds.centerX(), restoredContextBounds.centerY(),
                restoredContextBounds.centerX() - 140, restoredContextBounds.centerY(), 140,
            )
            assertTrue(
                "Sliding to Emojis and releasing should reopen the emoji panel",
                device.wait(Until.hasObject(By.desc("Search emoji")), 3_000),
            )
        }
    }

    @Test
    fun clipboardToolbarPastesOnlyAfterExplicitTap() = withFluidIme {
        ActivityScenario.launch(KeyboardActivity::class.java).use {
            val editor = device.findObject(By.desc("Standard text input test field"))
            assertTrue("Standard test editor was not shown", editor != null)
            editor.click()
            assertTrue(
                "Fluid Keyboard did not appear before the clipboard pin test",
                device.wait(Until.hasObject(By.desc("Fluid Keyboard input privacy: normal")), 10_000),
            )
            listOf("F", "l", "u", "i", "d").forEach { key ->
                device.wait(Until.findObject(By.desc(key.lowercase())), 5_000).click()
            }

            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("test", " pasted sample"))

            val paste = device.wait(Until.findObject(By.desc("Open clipboard")), 5_000)
            assertTrue("Clipboard toolbar control was not available", paste != null)
            val microphone = device.findObject(By.desc("Start dictation"))
            assertTrue("Clipboard control should be at the toolbar's right edge", paste.visibleBounds.centerX() > microphone.visibleBounds.centerX())
            paste.click()
            val pasteCard = device.wait(Until.findObject(By.textContains("pasted sample")), 5_000)
            assertTrue("Clipboard panel did not show the current clip as a card", pasteCard != null)
            pasteCard.click()

            val pastedText = device.findObject(By.desc("Standard text input test field")).text
            assertEquals(
                "Clipboard text should append after the composing word only after explicit tap.",
                "Fluid pasted sample",
                pastedText,
            )
        }
    }


    @Test
    fun clipboardHistoryShowsMultipleRecentItemsNewestFirstAndPastesOnSelection() = withFluidIme {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = SharedPreferencesClipboardHistoryStore(context)
        store.clear()
        store.setEnabled(true)
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        try {
            ActivityScenario.launch(KeyboardActivity::class.java).use {
                val editor = device.wait(Until.findObject(By.desc("Standard text input test field")), 5_000)
                assertTrue("Standard test editor was not shown", editor != null)
                editor.click()
                assertTrue(
                    "Fluid Keyboard did not appear before clipboard history testing",
                    device.wait(Until.hasObject(By.desc("Fluid Keyboard input privacy: normal")), 10_000),
                )

                clipboard.setPrimaryClip(ClipData.newPlainText("test", "first clipboard item"))
                val firstDeadline = android.os.SystemClock.uptimeMillis() + 5_000
                while (store.list().none { it.text == "first clipboard item" } &&
                    android.os.SystemClock.uptimeMillis() < firstDeadline
                ) android.os.SystemClock.sleep(100)
                clipboard.setPrimaryClip(ClipData.newPlainText("test", "second clipboard item"))
                val secondDeadline = android.os.SystemClock.uptimeMillis() + 5_000
                while (store.list().firstOrNull()?.text != "second clipboard item" &&
                    android.os.SystemClock.uptimeMillis() < secondDeadline
                ) android.os.SystemClock.sleep(100)

                assertEquals(
                    "Clipboard history should keep both recent copies in newest-first order.",
                    listOf("second clipboard item", "first clipboard item"),
                    store.list().take(2).map { it.text },
                )
                device.wait(Until.findObject(By.desc("Open clipboard")), 5_000).click()
                val second = device.wait(Until.findObject(By.textContains("second clipboard item")), 5_000)
                val first = device.wait(Until.findObject(By.textContains("first clipboard item")), 5_000)
                assertTrue("Both recent clipboard entries should be displayed", second != null && first != null)
                assertTrue("Newest clipboard entry should appear first", second.visibleBounds.centerX() < first.visibleBounds.centerX())
                second.click()
                assertEquals(
                    "A history item should paste only after the user selects it.",
                    "second clipboard item",
                    device.findObject(By.desc("Standard text input test field")).text,
                )
            }
        } finally {
            store.setEnabled(false)
        }
    }

    @Test
    fun clipboardMenuPinsOnlyAfterExplicitActionAndInsertsPinnedText() = withFluidIme {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = SharedPreferencesPinnedSnippetStore(context)
        store.list().forEach { store.remove(it.id) }
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

        ActivityScenario.launch(KeyboardActivity::class.java).use {
            val editor = device.findObject(By.desc("Standard text input test field"))
            assertTrue("Standard test editor was not shown", editor != null)
            editor.click()
            listOf("F", "l", "u", "i", "d").forEach { key ->
                val letter = device.wait(Until.findObject(By.desc(key.lowercase())), 5_000)
                assertTrue("Letter key $key was not shown", letter != null)
                letter.click()
            }
            val space = device.wait(Until.findObject(By.desc("Space")), 5_000)
            assertTrue("Space key was not shown", space != null)
            space.click()

            // Set clipboard after a real typing interaction with the active IME.
            clipboard.setPrimaryClip(ClipData.newPlainText("test", "Pinned from keyboard"))

            val toolbarBeforePin = device.wait(
                Until.findObject(By.desc("Open clipboard")),
                5_000,
            )
            assertTrue("Clipboard toolbar control was unavailable", toolbarBeforePin != null)
            toolbarBeforePin.click()
            val pinAction = device.wait(Until.findObject(By.desc("Pin current clipboard")), 5_000)
            assertTrue("Explicit pin action was not available", pinAction != null)
            pinAction.click()
            val pinDeadline = android.os.SystemClock.uptimeMillis() + 5_000
            var pinnedText = SharedPreferencesPinnedSnippetStore(context).list().singleOrNull()?.text
            while (pinnedText != "Pinned from keyboard" &&
                android.os.SystemClock.uptimeMillis() < pinDeadline
            ) {
                android.os.SystemClock.sleep(100)
                pinnedText = SharedPreferencesPinnedSnippetStore(context).list().singleOrNull()?.text
            }
            assertEquals(
                "Clipboard content was not pinned after the explicit action",
                "Pinned from keyboard",
                pinnedText,
            )

            val snippet = device.wait(
                Until.findObject(By.desc("Paste Pinned from keyboard")),
                5_000,
            )
            assertTrue("Saved snippet was not shown as a clipboard card", snippet != null)
            snippet.click()

            val insertedText = device.findObject(By.desc("Standard text input test field")).text
            assertEquals("Pinned snippet was not inserted into the active editor.", "Fluid Pinned from keyboard", insertedText)
        }

        store.list().forEach { store.remove(it.id) }
    }

    @Test
    fun cursorKeysRetainTapNavigationAndLongPressInsertPunctuation() = withFluidIme {
        ActivityScenario.launch(KeyboardActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContentView(EditText(activity).apply {
                    inputType = InputType.TYPE_CLASS_TEXT
                    setSingleLine(true)
                    imeOptions = EditorInfo.IME_ACTION_NONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI
                    contentDescription = "Punctuation placement test field"
                })
            }
            val editor = device.wait(Until.findObject(By.desc("Punctuation placement test field")), 5_000)
            assertTrue("Punctuation test editor was not shown", editor != null)
            editor.click()

            listOf("a", "b").forEach { key ->
                device.wait(Until.findObject(By.desc(key)), 5_000).click()
            }
            val left = device.wait(Until.findObject(By.desc("Move cursor left; hold to insert comma")), 5_000)
            assertTrue("Cursor-back key was not available", left != null)
            left.click()
            device.wait(Until.findObject(By.desc("c")), 5_000).click()
            assertEquals("A short tap should still move the cursor left", "acb", editor.text)
            left.longClick()
            val right = device.wait(Until.findObject(By.desc("Move cursor right; hold to insert period")), 5_000)
            assertTrue("Cursor-forward key was not available", right != null)
            right.longClick()
            assertTrue(
                "Comma and period should be inserted from the cursor keys' long-press positions",
                editor.text == "ac,.b",
            )
            assertTrue(
                "The numbers toggle should remain available as a direct symbols-page action",
                device.findObject(By.desc("Switch to numbers and symbols")) != null,
            )
            device.findObject(By.desc("Switch to numbers and symbols")).click()
            assertTrue("Symbols page did not expose @", device.wait(Until.hasObject(By.text("@")), 3_000))
        }
    }

    @Test
    fun composingWordIsRememberedOnlyWhenOptedInAndNeverInPasswordEditors() = withFluidIme {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = SharedPreferencesKeyboardLearningStore(context)
        store.clear()
        store.setEnabled(true)
        try {
            ActivityScenario.launch(KeyboardActivity::class.java).use {
                val editor = device.wait(
                    Until.findObject(By.desc("Standard text input test field")),
                    5_000,
                )
                assertTrue("Standard text editor was not shown", editor != null)
                editor.click()
                assertTrue(
                    "Fluid Keyboard did not appear before the learning test",
                    device.wait(Until.hasObject(By.desc("Fluid Keyboard input privacy: normal")), 10_000),
                )

                listOf("P", "r", "i", "v", "a", "t", "e").forEach { key ->
                    val button = device.wait(Until.findObject(By.desc(key.lowercase())), 5_000)
                    assertTrue("Letter key $key was not shown", button != null)
                    button.click()
                }
                val space = device.wait(Until.findObject(By.desc("Space")), 5_000)
                assertTrue("Space key was not shown", space != null)
                space.click()
            }

            ActivityScenario.launch(KeyboardPrivacySettingsActivity::class.java).use {
                assertFalse(
                    "A one-off word must not enter the visible lexicon when the keyboard closes",
                    device.wait(Until.hasObject(By.textContains("private")), 1_000),
                )
            }

            ActivityScenario.launch(KeyboardActivity::class.java).use {
                val editor = device.wait(
                    Until.findObject(By.desc("Standard text input test field")),
                    5_000,
                )
                assertTrue("Standard text editor was not shown for repeat confirmation", editor != null)
                editor.click()
                listOf("P", "r", "i", "v", "a", "t", "e").forEach { key ->
                    val button = device.wait(Until.findObject(By.text(key)), 5_000)
                    assertTrue("Letter key $key was not shown", button != null)
                    button.click()
                }
                val space = device.wait(Until.findObject(By.desc("Space")), 5_000)
                assertTrue("Space key was not shown", space != null)
                space.click()
            }

            ActivityScenario.launch(KeyboardPrivacySettingsActivity::class.java).use {
                assertTrue(
                    "A dictionary-confirmed word committed twice should become visible in the opt-in lexicon",
                    waitUntil(5_000) { store.list().any { it.word == "private" } },
                )
            }

            ActivityScenario.launch(KeyboardActivity::class.java).use {
                val password = device.wait(
                    Until.findObject(By.desc("Sensitive password input test field")),
                    5_000,
                )
                assertTrue("Password editor was not shown", password != null)
                password.click()

                listOf("S", "e", "c", "r", "e", "t").forEach { key ->
                    val button = device.wait(Until.findObject(By.desc(key.lowercase())), 5_000)
                    assertTrue("Password entry key $key was not shown", button != null)
                    button.click()
                }
                val passwordSpace = device.wait(Until.findObject(By.desc("Space")), 5_000)
                assertTrue("Password editor Space key was not shown", passwordSpace != null)
                passwordSpace.click()

                ActivityScenario.launch(KeyboardPrivacySettingsActivity::class.java).use {
                    assertFalse(
                        "Password text must never appear in the learned-word list",
                        device.wait(Until.hasObject(By.textContains("secret")), 1_000),
                    )
                }
            }
        } finally {
            store.clear()
            store.setEnabled(false)
        }
    }

    @Test
    fun deterministicSuggestionsCanBeCommittedAndProvideNextWordCandidates() = withFluidIme {
        ActivityScenario.launch(KeyboardActivity::class.java).use {
            val editorDescription = "Standard text input test field"
            val editor = device.findObject(By.desc(editorDescription))
            assertTrue("Standard test editor was not shown", editor != null)
            editor.click()

            listOf("T", "e", "h").forEach { key ->
                val button = device.wait(Until.findObject(By.text(key)), 5_000)
                assertTrue("Keyboard key $key was not available", button != null)
                button.click()
            }

            val correction = device.wait(Until.findObject(By.desc("Suggestion the")), 5_000)
            assertTrue("A typo correction should be offered without silently replacing text", correction != null)
            clickFresh("Suggestion the")
            assertTrue(
                "Tapping the correction did not update the focused editor",
                device.wait(Until.hasObject(By.textContains("the")), 5_000),
            )

            val space = device.wait(Until.findObject(By.desc("Space")), 5_000)
            assertTrue("Space key was not available", space != null)
            space.click()

            val i = device.wait(Until.findObject(By.text("i")), 5_000)
            assertTrue("Ordinary Space should leave the next word lowercase", i != null)
            i.click()
            space.click()

            val nextWord = device.wait(Until.findObject(By.desc("Suggestion am")), 5_000)
            assertTrue("Local next-word candidate was not shown after 'i '", nextWord != null)
            clickFresh("Suggestion am")

            val finalText = device.findObject(By.desc(editorDescription)).text.orEmpty()
            assertEquals("Selected next-word candidate should be committed with a trailing separator.", "the i am ", finalText)
        }
    }

    @Test
    fun predictionDismissalIsContextScopedAndNewTypingRefreshesCandidates() = withFluidIme {
        ActivityScenario.launch(KeyboardActivity::class.java).use {
            val editor = device.findObject(By.desc("Standard text input test field"))
            assertTrue("Standard test editor was not shown", editor != null)
            editor.click()

            listOf("H", "e", "l").forEach { key ->
                val button = device.wait(Until.findObject(By.text(key)), 5_000)
                assertTrue("Keyboard key $key was not available", button != null)
                button.click()
            }

            assertTrue(
                "The local completion was not shown before dismissal",
                device.wait(Until.hasObject(By.desc("Suggestion hello")), 5_000),
            )
            val dismiss = device.wait(Until.findObject(By.desc("Dismiss suggestions")), 5_000)
            assertTrue("Suggestion dismissal control was missing", dismiss != null)
            dismiss.click()

            assertTrue(
                "Dismissed candidates should disappear for the current composing context",
                device.wait(
                    Until.gone(By.desc("Suggestion hello")),
                    3_000,
                ),
            )
            assertTrue(
                "The dismissal control should also disappear with the candidate row",
                device.wait(Until.gone(By.desc("Dismiss suggestions")), 3_000),
            )

            val finalLetter = device.wait(Until.findObject(By.text("l")), 5_000)
            assertTrue("The next letter key was not available", finalLetter != null)
            finalLetter.click()
            assertTrue(
                "Typing a new character should refresh suggestions",
                device.wait(Until.hasObject(By.desc("Suggestion hello")), 5_000),
            )
        }
    }

    @Test
    fun sensitiveEditorsNeverShowPredictionCandidates() = withFluidIme {
        ActivityScenario.launch(KeyboardActivity::class.java).use {
            val password = device.findObject(By.desc("Sensitive password input test field"))
            assertTrue("Password test editor was not shown", password != null)
            password.click()

            listOf("h", "e", "l").forEach { key ->
                val button = device.wait(Until.findObject(By.text(key)), 5_000)
                assertTrue("Password entry key $key was not shown", button != null)
                button.click()
            }

            assertTrue(
                "Sensitive editor must suppress suggestion candidates",
                device.findObject(By.desc("Suggestion hello")) == null &&
                    device.findObject(By.desc("Suggestion help")) == null,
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
                    Until.hasObject(By.desc("Fluid Keyboard input privacy: sensitive")),
                    10_000,
                ),
            )
            assertTrue(
                "Clipboard control must be hidden in sensitive editors",
                device.findObject(By.desc("Open clipboard")) == null,
            )
            val dictation = device.findObject(By.desc("Start dictation"))
            assertTrue("Dictation control must be present but disabled in sensitive editors", dictation != null && !dictation.isEnabled)
        }
    }
}
