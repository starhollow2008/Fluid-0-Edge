package app.fluid.keyboard

import android.inputmethodservice.InputMethodService
import android.util.Log
import android.text.InputType
import android.view.KeyEvent
import android.view.View
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/**
 * First native Fluid IME shell.
 *
 * This service deliberately does not inspect surrounding text, collect typed content, log
 * keystrokes, learn vocabulary, access the clipboard, or call Fluid Core/AI. It provides the
 * editor-facing mechanics needed for ordinary text entry while later prediction/layout slices
 * remain independent.
 */
class FluidKeyboardService : InputMethodService() {
    private companion object {
        const val TAG = "FluidKeyboard"
    }

    private val composing = StringBuilder()

    private var rootView: LinearLayout? = null
    private var privacyStatus: TextView? = null
    private var actionKey: Button? = null
    private var shifted = true
    private var sensitiveEditor = false
    private var currentAction = EditorInfo.IME_ACTION_UNSPECIFIED

    override fun onCreateInputView(): View {
        return createKeyboardView().also { rootView = it }
    }

    override fun onStartInput(attribute: EditorInfo, restarting: Boolean) {
        // Finish any previous editor's composing region before InputMethodService swaps
        // currentInputConnection to the new editor.
        finishTrackedComposition()
        super.onStartInput(attribute, restarting)
        shifted = true
        sensitiveEditor = EditorPrivacyPolicy.isSensitive(attribute)
        currentAction = attribute.imeOptions and EditorInfo.IME_MASK_ACTION
        Log.d(TAG, "onStartInput action=$currentAction connection=${currentInputConnection != null}")
        refreshInputState()
    }

    override fun onStartInputView(info: EditorInfo, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        sensitiveEditor = EditorPrivacyPolicy.isSensitive(info)
        currentAction = info.imeOptions and EditorInfo.IME_MASK_ACTION
        Log.d(TAG, "onStartInputView action=$currentAction connection=${currentInputConnection != null}")
        refreshInputState()
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        finishTrackedComposition()
        super.onFinishInputView(finishingInput)
    }

    override fun onUpdateSelection(
        oldSelStart: Int,
        oldSelEnd: Int,
        newSelStart: Int,
        newSelEnd: Int,
        candidatesStart: Int,
        candidatesEnd: Int,
    ) {
        super.onUpdateSelection(
            oldSelStart,
            oldSelEnd,
            newSelStart,
            newSelEnd,
            candidatesStart,
            candidatesEnd,
        )
        if (composing.isNotEmpty()) {
            val selectionStillInsideComposition =
                candidatesStart >= 0 &&
                    candidatesEnd >= candidatesStart &&
                    newSelStart in candidatesStart..candidatesEnd &&
                    newSelEnd in candidatesStart..candidatesEnd
            if (!selectionStillInsideComposition) composing.clear()
        }
    }

    override fun onFinishInput() {
        finishTrackedComposition()
        sensitiveEditor = false
        currentAction = EditorInfo.IME_ACTION_UNSPECIFIED
        super.onFinishInput()
    }

    /** Keep the IME surface compact in landscape and on large display configurations. */
    override fun onEvaluateFullscreenMode(): Boolean = false

    private fun createKeyboardView(): LinearLayout {
        val horizontalPadding = dp(4)
        val topPadding = dp(6)
        val bottomPadding = dp(6)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(horizontalPadding, topPadding, horizontalPadding, bottomPadding)
            isFocusable = false
        }

        // On gesture-navigation devices the IME window can extend behind the transparent
        // navigation bar. Keep the bottom key row in the tappable area instead of placing
        // Enter/Space under the system navigation handle.
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val navigationBarBottom =
                insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
            view.setPadding(
                horizontalPadding,
                topPadding,
                horizontalPadding,
                bottomPadding + navigationBarBottom,
            )
            insets
        }

        privacyStatus = TextView(this).apply {
            textSize = 12f
            setPadding(dp(8), dp(2), dp(8), dp(6))
            contentDescription = "Fluid Keyboard input privacy status"
        }
        root.addView(
            privacyStatus,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ),
        )

        root.addView(keyRow("qwertyuiop".map(Char::toString).toTypedArray()))
        root.addView(keyRow("asdfghjkl".map(Char::toString).toTypedArray()))
        root.addView(
            keyRow(
                arrayOf("Shift", "z", "x", "c", "v", "b", "n", "m", "Delete"),
            ),
        )

        val bottom = keyRow(arrayOf("Select", "←", "Space", "→", "Enter"))
        root.addView(bottom)
        actionKey = bottom.getChildAt(bottom.childCount - 1) as? Button

        refreshInputState()
        return root
    }

    private fun keyRow(labels: Array<String>): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(2), 0, dp(2))
        }
        labels.forEach { label ->
            val button = Button(this).apply {
                text = displayLabel(label)
                tag = label
                textSize = when (label) {
                    "Space" -> 11f
                    "Shift", "Delete", "Select", "Enter" -> 10f
                    else -> 15f
                }
                isAllCaps = false
                minWidth = 0
                minimumWidth = 0
                minHeight = dp(42)
                minimumHeight = dp(42)
                setPadding(dp(1), 0, dp(1), 0)
                contentDescription = when (label) {
                    "Delete" -> "Delete previous character"
                    "Select" -> "Select all text"
                    "Space" -> "Space"
                    "Shift" -> "Toggle uppercase"
                    "Enter" -> actionLabel()
                    "←" -> "Move cursor left"
                    "→" -> "Move cursor right"
                    else -> label
                }
                setOnClickListener {
                    if (label == "Enter") {
                        Log.d(TAG, "action key click listener invoked")
                        privacyStatus?.text = "Fluid Keyboard · action key pressed"
                    }
                    handleKey(label)
                }
            }
            val weight = when (label) {
                "Space" -> 2.2f
                "Shift", "Delete", "Select", "Enter" -> 1.25f
                else -> 1f
            }
            row.addView(
                button,
                LinearLayout.LayoutParams(0, dp(44), weight).apply {
                    setMargins(dp(1), 0, dp(1), 0)
                },
            )
            if (label == "Enter") actionKey = button
        }
        return row
    }

    private fun handleKey(label: String) {
        when (label) {
            "Shift" -> {
                shifted = !shifted
                refreshInputState()
            }
            "Delete" -> deleteBackward()
            "Space" -> commitSeparator(" ")
            "Enter" -> {
                Log.d(TAG, "action key clicked action=$currentAction connection=${currentInputConnection != null}")
                performEditorAction()
            }
            "←" -> moveCursor(KeyEvent.KEYCODE_DPAD_LEFT)
            "→" -> moveCursor(KeyEvent.KEYCODE_DPAD_RIGHT)
            "Select" -> {
                finishTrackedComposition()
                currentInputConnection?.performContextMenuAction(android.R.id.selectAll)
            }
            else -> {
                if (label.length == 1) {
                    val character = if (shifted) label.uppercase() else label.lowercase()
                    appendComposing(character)
                    shifted = false
                    refreshInputState()
                }
            }
        }
    }

    private fun appendComposing(value: String) {
        val connection = currentInputConnection ?: return
        composing.append(value)
        connection.setComposingText(composing.toString(), 1)
    }

    private fun commitSeparator(value: String) {
        val connection = currentInputConnection ?: return
        // commitText commits and replaces the current composing region as one editor operation.
        composing.clear()
        connection.commitText(value, 1)
        shifted = true
        refreshInputState()
    }

    private fun deleteBackward() {
        val connection = currentInputConnection ?: return
        if (composing.isNotEmpty()) {
            composing.deleteCharAt(composing.length - 1)
            if (composing.isNotEmpty()) {
                connection.setComposingText(composing.toString(), 1)
            } else {
                connection.setComposingText("", 1)
                connection.finishComposingText()
            }
            return
        }

        // Code-point deletion avoids splitting surrogate pairs in editors that contain emoji.
        connection.deleteSurroundingTextInCodePoints(1, 0)
    }

    private fun finishTrackedComposition() {
        val connection = currentInputConnection
        if (composing.isNotEmpty()) {
            connection?.finishComposingText()
            composing.clear()
        }
    }

    private fun moveCursor(keyCode: Int) {
        finishTrackedComposition()
        val connection = currentInputConnection ?: return
        connection.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        connection.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
    }

    private fun performEditorAction() {
        val connection = currentInputConnection
        if (connection == null) {
            privacyStatus?.text = "Fluid Keyboard · editor connection unavailable"
            return
        }
        finishTrackedComposition()
        val action = when (currentAction) {
            EditorInfo.IME_ACTION_GO,
            EditorInfo.IME_ACTION_SEARCH,
            EditorInfo.IME_ACTION_SEND,
            EditorInfo.IME_ACTION_NEXT,
            EditorInfo.IME_ACTION_DONE,
            EditorInfo.IME_ACTION_PREVIOUS -> currentAction
            else -> EditorInfo.IME_ACTION_UNSPECIFIED
        }

        // The standard action key is an explicit editor-action gesture, not a hardware
        // Enter press. Passing false intentionally allows Search/Done even when the editor
        // sets IME_FLAG_NO_ENTER_ACTION (that flag only suppresses Enter-key default actions).
        // Dispatch the action advertised by the focused EditorInfo directly through the
        // current InputConnection. This targets the editor that owns the connection and
        // avoids relying on InputMethodService's default-action fallback heuristics.
        Log.d(TAG, "performEditorAction requested=$action connection=${connection != null}")
        val directPerformed = action != EditorInfo.IME_ACTION_UNSPECIFIED &&
            connection.performEditorAction(action)
        // InputMethodService provides the platform's default dispatch path when the
        // editor's InputConnection declines the direct action.
        val performed = directPerformed ||
            (action != EditorInfo.IME_ACTION_UNSPECIFIED && sendDefaultEditorAction(false))
        Log.d(TAG, "editor action direct=$directPerformed final=$performed")
        privacyStatus?.text = if (performed) {
            "Fluid Keyboard · dispatched ${actionLabel()}"
        } else {
            "Fluid Keyboard · no editor action; sending Enter"
        }
        if (!performed) {
            // Preserve a usable fallback for editors that expose no supported action.
            sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER)
        }
    }

    private fun actionLabel(): String = when (currentAction) {
        EditorInfo.IME_ACTION_GO -> "Go"
        EditorInfo.IME_ACTION_SEARCH -> "Search"
        EditorInfo.IME_ACTION_SEND -> "Send"
        EditorInfo.IME_ACTION_NEXT -> "Next"
        EditorInfo.IME_ACTION_DONE -> "Done"
        EditorInfo.IME_ACTION_PREVIOUS -> "Previous"
        else -> "Enter"
    }

    private fun displayLabel(label: String): String = when (label) {
        "Space" -> "space"
        "Delete" -> "⌫"
        "Select" -> "SEL"
        "Enter" -> actionLabel()
        "Shift" -> if (shifted) "⇧" else "⬆"
        else -> if (shifted && label.length == 1) label.uppercase() else label
    }

    private fun refreshInputState() {
        privacyStatus?.text = if (sensitiveEditor) {
            "Sensitive field · learning and context disabled"
        } else {
            "Fluid Keyboard · local text entry"
        }
        actionKey?.apply {
            text = actionLabel()
            contentDescription = "Editor action ${actionLabel()}"
        }
        rootView?.let { view ->
            // The key labels are refreshed without examining the text in the editor.
            for (rowIndex in 0 until view.childCount) {
                val row = view.getChildAt(rowIndex) as? LinearLayout ?: continue
                for (keyIndex in 0 until row.childCount) {
                    val button = row.getChildAt(keyIndex) as? Button ?: continue
                    val tag = button.tag as? String ?: continue
                    button.text = displayLabel(tag)
                }
            }
        }
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()
}

/** Pure editor metadata policy; no text or surrounding-content inspection is required. */
internal object EditorPrivacyPolicy {
    fun isSensitive(editorInfo: EditorInfo): Boolean =
        isSensitive(editorInfo.inputType, editorInfo.imeOptions)

    fun isSensitive(inputType: Int, imeOptions: Int): Boolean {
        if ((imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0) {
            return true
        }

        val inputClass = inputType and InputType.TYPE_MASK_CLASS
        val variation = inputType and InputType.TYPE_MASK_VARIATION
        return when (inputClass) {
            InputType.TYPE_CLASS_TEXT -> variation in setOf(
                InputType.TYPE_TEXT_VARIATION_PASSWORD,
                InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
                InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
            )
            InputType.TYPE_CLASS_NUMBER ->
                variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
            else -> false
        }
    }
}

