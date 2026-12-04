package app.fluid.keyboard

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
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
                    Until.hasObject(By.desc("Fluid Keyboard input privacy: normal")),
                    10_000,
                ),
            )

            assertTrue("Clipboard toolbar control was missing", device.findObject(By.desc("Open clipboard and pinned snippets")) != null)
            assertTrue("Dictation toolbar control was missing", device.findObject(By.desc("Start dictation")) != null)
            assertTrue("Language toolbar control was missing", device.findObject(By.desc("Select input language")) != null)
            assertTrue("Suggestion strip was missing", device.findObject(By.desc("Typing suggestions")) != null)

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
    fun spaceCommitsComposingWordAndNumberRowInsertsDigits() = withFluidIme {
        ActivityScenario.launch(KeyboardActivity::class.java).use {
            val editorDescription = "Standard text input test field"
            val editor = device.findObject(By.desc(editorDescription))
            assertTrue("Standard test editor was not shown", editor != null)
            editor.click()

            listOf("F", "l", "u", "i", "d").forEach { key ->
                val keyButton = device.wait(Until.findObject(By.text(key)), 5_000)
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
    fun clipboardToolbarPastesOnlyAfterExplicitTap() = withFluidIme {
        ActivityScenario.launch(KeyboardActivity::class.java).use {
            val editor = device.findObject(By.desc("Standard text input test field"))
            assertTrue("Standard test editor was not shown", editor != null)
            editor.click()
            listOf("F", "l", "u", "i", "d").forEach { key ->
                device.wait(Until.findObject(By.text(key)), 5_000).click()
            }

            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("test", " pasted sample"))

            val paste = device.wait(Until.findObject(By.desc("Open clipboard and pinned snippets")), 5_000)
            assertTrue("Clipboard toolbar control was not available", paste != null)
            paste.click()
            val pasteAction = device.wait(Until.findObject(By.text("Paste current clipboard")), 5_000)
            assertTrue("Explicit clipboard paste action was not available", pasteAction != null)
            pasteAction.click()

            val pastedText = device.findObject(By.desc("Standard text input test field")).text
            assertEquals(
                "Clipboard text should append after the composing word only after explicit tap.",
                "Fluid pasted sample",
                pastedText,
            )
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
                val letter = device.wait(Until.findObject(By.text(key)), 5_000)
                assertTrue("Letter key $key was not shown", letter != null)
                letter.click()
            }
            val space = device.wait(Until.findObject(By.desc("Space")), 5_000)
            assertTrue("Space key was not shown", space != null)
            space.click()

            // Set clipboard after a real typing interaction with the active IME.
            clipboard.setPrimaryClip(ClipData.newPlainText("test", "Pinned from keyboard"))

            val toolbarBeforePin = device.wait(
                Until.findObject(By.desc("Open clipboard and pinned snippets")),
                5_000,
            )
            assertTrue("Clipboard toolbar control was unavailable", toolbarBeforePin != null)
            toolbarBeforePin.click()
            val pinAction = device.wait(Until.findObject(By.text("Pin current clipboard")), 5_000)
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

            val toolbarAfterPin = device.wait(
                Until.findObject(By.desc("Open clipboard and pinned snippets")),
                5_000,
            )
            assertTrue("Clipboard toolbar disappeared after pinning", toolbarAfterPin != null)
            toolbarAfterPin.click()
            val insertAction = device.wait(
                Until.findObject(By.text("Insert pinned snippet (1)")),
                5_000,
            )
            assertTrue("Pinned snippet insert action was not available", insertAction != null)
            insertAction.click()

            val snippet = device.wait(
                Until.findObject(By.textContains("Pinned from keyboard")),
                5_000,
            )
            assertTrue("Saved snippet was not shown in insert picker", snippet != null)
            snippet.click()

            val insertedText = device.findObject(By.desc("Standard text input test field")).text
            assertEquals("Pinned snippet was not inserted into the active editor.", "Fluid Pinned from keyboard", insertedText)
        }

        store.list().forEach { store.remove(it.id) }
    }

    @Test
    fun cursorKeysKeepTapActionsAndExposeLongPressMenus() = withFluidIme {
        ActivityScenario.launch(KeyboardActivity::class.java).use {
            val editor = device.findObject(By.desc("Standard text input test field"))
            assertTrue("Standard test editor was not shown", editor != null)
            editor.click()

            val left = device.wait(Until.findObject(By.desc("Move cursor left")), 5_000)
            assertTrue("Cursor-back key was not available", left != null)
            val select = device.wait(Until.findObject(By.desc("Select all text")), 5_000)
            assertTrue("Select-all action was not available", select != null)
            assertTrue(
                "Cursor-back must be the primary left-most bottom-row control",
                left.visibleBounds.centerX() < select.visibleBounds.centerX(),
            )
            left.longClick()
            assertTrue(
                "Cursor-back long press did not expose emoji action",
                device.wait(Until.hasObject(By.text("Emoji")), 3_000),
            )
            assertTrue(
                "Cursor-back long press did not expose language action",
                device.wait(Until.hasObject(By.text("Languages")), 3_000),
            )
            assertTrue(
                "Cursor-back long press did not expose settings action",
                device.wait(Until.hasObject(By.text("Keyboard settings")), 3_000),
            )
            device.pressBack()

            val right = device.wait(Until.findObject(By.desc("Move cursor right")), 5_000)
            assertTrue("Cursor-forward key was not available", right != null)
            right.longClick()
            assertTrue(
                "Cursor-forward long press did not expose comma choice",
                device.wait(Until.hasObject(By.text("Comma ,")), 3_000),
            )
            assertTrue(
                "Cursor-forward long press did not expose period choice",
                device.wait(Until.hasObject(By.text("Period .")), 3_000),
            )
            device.pressBack()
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
                    "A word committed twice should become visible in the opt-in lexicon",
                    device.wait(Until.hasObject(By.textContains("private")), 5_000),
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
                    val button = device.wait(Until.findObject(By.text(key)), 5_000)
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

            val i = device.wait(Until.findObject(By.text("I")), 5_000)
            assertTrue("Uppercase I key was not available after Space", i != null)
            i.click()
            space.click()

            val nextWord = device.wait(Until.findObject(By.desc("Suggestion am")), 5_000)
            assertTrue("Local next-word candidate was not shown after 'I '", nextWord != null)
            clickFresh("Suggestion am")

            val finalText = device.findObject(By.desc(editorDescription)).text.orEmpty()
            assertEquals("Selected next-word candidate should be committed with a trailing separator.", "the I am ", finalText)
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

            listOf("H", "e", "l").forEach { key ->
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
                device.findObject(By.desc("Open clipboard and pinned snippets")) == null,
            )
            val dictation = device.findObject(By.desc("Start dictation"))
            assertTrue("Dictation control must be present but disabled in sensitive editors", dictation != null && !dictation.isEnabled)
        }
    }
}
