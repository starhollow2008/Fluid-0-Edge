package app.fluid.keyboard

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.inputmethodservice.InputMethodService
import android.provider.Settings
import android.text.InputType
import android.util.Log
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

/**
 * First native Fluid IME shell.
 *
 * This service deliberately does not inspect surrounding text, collect typed content, log
 * keystrokes or learn vocabulary. Clipboard text is read only after an explicit user tap, and
 * ordinary typing remains independent of Fluid Core/AI.
 */
class FluidKeyboardService : InputMethodService() {
    private companion object {
        const val TAG = "FluidKeyboard"
        const val MAX_CLIPBOARD_CHARACTERS = 8_192
        const val DELETE_REPEAT_INITIAL_DELAY_MS = 420L
        const val DELETE_REPEAT_INTERVAL_MS = 55L
    }

    private val composing = StringBuilder()
    private val pinnedSnippetStore: PinnedSnippetStore by lazy {
        SharedPreferencesPinnedSnippetStore(applicationContext)
    }
    private val keyboardLearningStore: KeyboardLearningStore by lazy {
        SharedPreferencesKeyboardLearningStore(applicationContext)
    }

    private var rootView: LinearLayout? = null
    private var privacyStatus: TextView? = null
    private var clipboardKey: Button? = null
    private var microphoneKey: Button? = null
    private var suggestionStrip: TextView? = null
    private var languageKey: Button? = null
    private var actionKey: Button? = null
    private var selectionStart = -1
    private var selectionEnd = -1
    private val repeatHandler = Handler(Looper.getMainLooper())
    private var repeatingDelete = false
    private val deleteRepeat = object : Runnable {
        override fun run() {
            if (!repeatingDelete) return
            deleteBackward()
            repeatHandler.postDelayed(this, DELETE_REPEAT_INTERVAL_MS)
        }
    }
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
        selectionStart = -1
        selectionEnd = -1
        stopDeleteRepeat()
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
        stopDeleteRepeat()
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
        selectionStart = newSelStart
        selectionEnd = newSelEnd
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
        stopDeleteRepeat()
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

        val toolbar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(0, dp(1), 0, dp(3))
        }
        privacyStatus = TextView(this).apply {
            text = "◈"
            textSize = 15f
            gravity = android.view.Gravity.CENTER
            contentDescription = "Fluid Keyboard input privacy: normal"
        }
        toolbar.addView(
            privacyStatus,
            LinearLayout.LayoutParams(dp(24), dp(38)),
        )
        clipboardKey = toolbarIconButton(R.drawable.ic_clipboard, "Open clipboard and pinned snippets") {
            clipboardKey?.let(::showClipboardMenu)
        }
        toolbar.addView(clipboardKey, LinearLayout.LayoutParams(dp(42), dp(38)))
        microphoneKey = toolbarIconButton(R.drawable.ic_microphone, "Start dictation") {
            Toast.makeText(this, "Dictation is not available yet.", Toast.LENGTH_SHORT).show()
        }
        toolbar.addView(microphoneKey, LinearLayout.LayoutParams(dp(42), dp(38)))
        suggestionStrip = TextView(this).apply {
            text = ""
            textSize = 13f
            gravity = android.view.Gravity.CENTER
            minHeight = dp(38)
            contentDescription = "Typing suggestions"
            isFocusable = false
        }
        toolbar.addView(
            suggestionStrip,
            LinearLayout.LayoutParams(0, dp(38), 1f),
        )
        languageKey = toolbarIconButton(R.drawable.ic_language, "Select input language") {
            selectInputLanguage()
        }
        toolbar.addView(languageKey, LinearLayout.LayoutParams(dp(44), dp(38)))
        root.addView(
            toolbar,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ),
        )

        root.addView(keyRow(arrayOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0")))
        root.addView(keyRow("qwertyuiop".map(Char::toString).toTypedArray()))
        root.addView(keyRow("asdfghjkl".map(Char::toString).toTypedArray()))
        root.addView(
            keyRow(
                arrayOf("Shift", "z", "x", "c", "v", "b", "n", "m", "Delete"),
            ),
        )

        val bottom = keyRow(arrayOf("←", "Select", "Space", "→", "Enter"))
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
                    handleKey(label)
                }
                if (label == "Delete") {
                    setOnTouchListener { view, event ->
                        when (event.actionMasked) {
                            MotionEvent.ACTION_DOWN -> {
                                view.isPressed = true
                                deleteBackward()
                                repeatingDelete = true
                                repeatHandler.postDelayed(deleteRepeat, DELETE_REPEAT_INITIAL_DELAY_MS)
                                true
                            }
                            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                                view.isPressed = false
                                stopDeleteRepeat()
                                true
                            }
                            MotionEvent.ACTION_MOVE -> {
                                val inside = event.x >= 0 && event.x < view.width &&
                                    event.y >= 0 && event.y < view.height
                                if (!inside) {
                                    view.isPressed = false
                                    stopDeleteRepeat()
                                }
                                true
                            }
                            else -> true
                        }
                    }
                }
                when (label) {
                    "←" -> setOnLongClickListener {
                        showLeftContextMenu(this)
                        true
                    }
                    "→" -> setOnLongClickListener {
                        showRightContextMenu(this)
                        true
                    }
                }
                if (label == "Delete") {
                    setCompoundDrawablesWithIntrinsicBounds(null, getDrawable(R.drawable.ic_backspace), null, null)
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
        // commitText replaces an active composing region. Finish it first so Space/punctuation
        // is appended after the word instead of replacing the word with the separator. Call the
        // platform even when our local tracker is empty: the editor may still own a composing span.
        rememberComposingWord()
        connection.finishComposingText()
        composing.clear()
        connection.commitText(value, 1)
        shifted = true
        refreshInputState()
    }

    private fun deleteBackward() {
        val connection = currentInputConnection ?: return
        if (EditorSelection.hasSelection(selectionStart, selectionEnd)) {
            // Let the editor handle deletion of its active selection. This avoids reading
            // selected text into the IME and preserves editor-specific selection semantics.
            sendDeleteKey(connection)
            return
        }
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

    private fun sendDeleteKey(connection: android.view.inputmethod.InputConnection) {
        connection.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL))
        connection.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DEL))
    }

    private fun stopDeleteRepeat() {
        repeatingDelete = false
        repeatHandler.removeCallbacks(deleteRepeat)
    }

    private fun finishTrackedComposition() {
        // The editor can retain a composing span even if the local tracker was invalidated by
        // an asynchronous selection update. Always finalize the platform span before inserting
        // a different kind of text.
        rememberComposingWord()
        currentInputConnection?.finishComposingText()
        composing.clear()
    }

    /** Learn only one normalized candidate word when the user opted in. */
    private fun rememberComposingWord() {
        if (composing.isEmpty()) return
        keyboardLearningStore.remember(
            word = composing.toString(),
            sensitiveEditor = sensitiveEditor,
        )
    }

    private fun moveCursor(keyCode: Int) {
        finishTrackedComposition()
        val connection = currentInputConnection ?: return
        connection.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        connection.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
    }

    private fun performEditorAction() {
        val connection = currentInputConnection
        if (connection == null) return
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
        Log.d(TAG, "performEditorAction requested=$action")
        val directPerformed = action != EditorInfo.IME_ACTION_UNSPECIFIED &&
            connection.performEditorAction(action)
        // InputMethodService provides the platform's default dispatch path when the
        // editor's InputConnection declines the direct action.
        val performed = directPerformed ||
            (action != EditorInfo.IME_ACTION_UNSPECIFIED && sendDefaultEditorAction(false))
        Log.d(TAG, "editor action direct=$directPerformed final=$performed")
        if (!performed) {
            // Preserve a usable fallback for editors that expose no supported action.
            sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER)
        }
    }

    private fun toolbarButton(
        label: String,
        description: String,
        onClick: () -> Unit,
    ): Button = Button(this).apply {
        text = label
        textSize = 15f
        isAllCaps = false
        minWidth = 0
        minimumWidth = 0
        minHeight = dp(36)
        minimumHeight = dp(36)
        setPadding(dp(2), 0, dp(2), 0)
        contentDescription = description
        setOnClickListener { onClick() }
    }

    private fun toolbarIconButton(
        icon: Int,
        description: String,
        onClick: () -> Unit,
    ): Button = toolbarButton("", description, onClick).apply {
        setCompoundDrawablesWithIntrinsicBounds(null, getDrawable(icon), null, null)
    }

    private fun showClipboardMenu(anchor: View) {
        if (sensitiveEditor) return
        val pinCount = pinnedSnippetStore.list().size
        PopupMenu(this, anchor).apply {
            menu.add("Paste current clipboard")
            menu.add("Pin current clipboard")
            menu.add("Insert pinned snippet (" + pinCount + ")").isEnabled = pinCount > 0
            menu.add("Manage pinned snippets")
            setOnMenuItemClickListener { item ->
                when (item.title.toString()) {
                    "Paste current clipboard" -> pasteFromClipboard()
                    "Pin current clipboard" -> pinClipboardText()
                    "Insert pinned snippet (" + pinCount + ")" -> anchor.post { showPinnedSnippets(anchor) }
                    "Manage pinned snippets" -> openPinnedSnippetManager()
                }
                true
            }
            show()
        }
    }

    private fun readClipboardText(): String? {
        // No clipboard reads happen before the user chooses Paste or Pin in the menu.
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val item = clipboard?.primaryClip
            ?.takeIf { it.itemCount > 0 }
            ?.getItemAt(0)
        val text = item?.text?.toString()
        return when {
            text.isNullOrEmpty() -> {
                Toast.makeText(this, "No plain-text clipboard item.", Toast.LENGTH_SHORT).show()
                null
            }
            text.length > MAX_CLIPBOARD_CHARACTERS -> {
                Toast.makeText(this, "Clipboard text is too large.", Toast.LENGTH_SHORT).show()
                null
            }
            else -> text
        }
    }

    private fun pasteFromClipboard() {
        if (sensitiveEditor) return
        readClipboardText()?.let(::commitInsertedText)
    }

    private fun pinClipboardText() {
        if (sensitiveEditor) return
        val text = readClipboardText() ?: return
        val title = text.lineSequence().firstOrNull()
            ?.replace(Regex("\\s+"), " ")
            ?.trim()
            ?.take(48)
            ?.ifBlank { null }
            ?: "Pinned text"
        val saved = pinnedSnippetStore.add(title, text)
        if (saved == null) {
            Toast.makeText(this, "Could not pin this item. The pin limit may be reached.", Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(this, "Snippet pinned.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showPinnedSnippets(anchor: View) {
        if (sensitiveEditor) return
        val snippets = pinnedSnippetStore.list()
        if (snippets.isEmpty()) {
            Toast.makeText(this, "No pinned snippets yet.", Toast.LENGTH_SHORT).show()
            return
        }

        // IME service contexts do not own an Activity window token. Use an anchored PopupMenu
        // in the input-method window rather than AlertDialog, which crashes with BadTokenException.
        PopupMenu(this, anchor).apply {
            snippets.forEachIndexed { index, snippet ->
                val preview = snippet.text.replace(Regex("\\s+"), " ").take(52)
                menu.add(0, index, index, snippet.title + ": " + preview)
            }
            setOnMenuItemClickListener { item ->
                snippets.getOrNull(item.itemId)?.let { commitInsertedText(it.text) }
                true
            }
            show()
        }
    }

    private fun openPinnedSnippetManager() {
        runCatching {
            startActivity(
                Intent(this, PinnedSnippetsActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }.onFailure {
            Toast.makeText(this, "Pinned snippets could not be opened.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun commitInsertedText(value: String) {
        finishTrackedComposition()
        currentInputConnection?.commitText(value, 1)
        shifted = true
        refreshInputState()
    }

    private fun selectInputLanguage() {
        // Cycle only through this IME's enabled subtypes. If the platform cannot switch,
        // fall back to the system picker so another enabled keyboard can still be selected.
        val switched = runCatching { switchToNextInputMethod(true) }.getOrDefault(false)
        if (!switched) {
            (getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)
                ?.showInputMethodPicker()
        }
    }

    private fun showLeftContextMenu(anchor: View) {
        PopupMenu(this, anchor).apply {
            menu.add("Languages")
            menu.add("Keyboard settings")
            setOnMenuItemClickListener { item ->
                when (item.title.toString()) {
                    "Languages" -> selectInputLanguage()
                    "Keyboard settings" -> openKeyboardSettings()
                }
                true
            }
            show()
        }
    }

    private fun showRightContextMenu(anchor: View) {
        PopupMenu(this, anchor).apply {
            menu.add("Comma ,")
            menu.add("Period .")
            setOnMenuItemClickListener { item ->
                val punctuation = if (item.title.toString().startsWith("Comma")) "," else "."
                commitSeparator(punctuation)
                true
            }
            show()
        }
    }

    private fun openKeyboardSettings() {
        runCatching {
            startActivity(
                Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }.onFailure {
            Toast.makeText(this, "Keyboard settings could not be opened.", Toast.LENGTH_SHORT).show()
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
        "Delete" -> ""
        "Select" -> "SEL"
        "Enter" -> actionLabel()
        "Shift" -> if (shifted) "⇧" else "⬆"
        else -> if (shifted && label.length == 1) label.uppercase() else label
    }

    private fun refreshInputState() {
        privacyStatus?.apply {
            text = ""
            setCompoundDrawablesWithIntrinsicBounds(
                null,
                getDrawable(if (sensitiveEditor) R.drawable.ic_privacy_sensitive else R.drawable.ic_privacy_normal),
                null,
                null,
            )
            contentDescription = if (sensitiveEditor) {
                "Fluid Keyboard input privacy: sensitive"
            } else {
                "Fluid Keyboard input privacy: normal"
            }
        }
        clipboardKey?.visibility = if (sensitiveEditor) View.GONE else View.VISIBLE
        microphoneKey?.isEnabled = !sensitiveEditor
        suggestionStrip?.visibility = if (sensitiveEditor) View.INVISIBLE else View.VISIBLE
        languageKey?.isEnabled = true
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

internal object EditorSelection {
    fun hasSelection(selectionStart: Int, selectionEnd: Int): Boolean =
        selectionStart >= 0 && selectionEnd >= 0 && selectionStart != selectionEnd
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

