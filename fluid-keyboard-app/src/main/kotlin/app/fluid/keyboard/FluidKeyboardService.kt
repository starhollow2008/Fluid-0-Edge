package app.fluid.keyboard

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.inputmethodservice.InputMethodService
import android.provider.Settings
import android.text.InputType
import android.util.Log
import android.view.KeyEvent
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodSubtype
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import java.util.Locale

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
    private var suggestionStrip: LinearLayout? = null
    private var suggestionController: LocalSuggestionController? = null
    private var lastCommittedWord: String? = null
    private var suggestionsDismissed = false
    private var languageKey: Button? = null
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
        suggestionController?.cancel()
        finishTrackedComposition()
        lastCommittedWord = null
        suggestionsDismissed = false
        super.onStartInput(attribute, restarting)
        shifted = true
        sensitiveEditor = EditorPrivacyPolicy.isSensitive(attribute)
        currentAction = attribute.imeOptions and EditorInfo.IME_MASK_ACTION
        Log.d(TAG, "onStartInput action=$currentAction connection=${currentInputConnection != null}")
        refreshInputState()
        requestSuggestions()
    }

    override fun onStartInputView(info: EditorInfo, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        sensitiveEditor = EditorPrivacyPolicy.isSensitive(info)
        currentAction = info.imeOptions and EditorInfo.IME_MASK_ACTION
        Log.d(TAG, "onStartInputView action=$currentAction connection=${currentInputConnection != null}")
        refreshInputState()
        requestSuggestions()
    }

    override fun onCurrentInputMethodSubtypeChanged(newSubtype: InputMethodSubtype) {
        super.onCurrentInputMethodSubtypeChanged(newSubtype)
        requestSuggestions()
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
        if (composing.isNotEmpty() &&
            candidatesStart >= 0 &&
            candidatesEnd >= candidatesStart
        ) {
            // Some editors report -1/-1 for the candidate range during intermediate
            // selection callbacks even while setComposingText() is still active. Treat
            // that as "unknown", not as proof that composition ended: clearing our tracker
            // here loses the word before Space can commit/learn it and can invalidate the
            // suggestion-dismissal context. Explicit cursor actions finalize composition
            // themselves; a valid range outside the selection is the reliable signal here.
            val selectionStillInsideComposition =
                newSelStart in candidatesStart..candidatesEnd &&
                    newSelEnd in candidatesStart..candidatesEnd
            if (!selectionStillInsideComposition) {
                composing.clear()
                lastCommittedWord = null
                suggestionController?.cancel()
                clearSuggestionViews()
            }
        }
    }

    override fun onFinishInput() {
        suggestionController?.cancel()
        finishTrackedComposition()
        lastCommittedWord = null
        suggestionsDismissed = false
        clearSuggestionViews()
        sensitiveEditor = false
        currentAction = EditorInfo.IME_ACTION_UNSPECIFIED
        super.onFinishInput()
    }

    override fun onDestroy() {
        suggestionController?.close()
        suggestionController = null
        super.onDestroy()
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
        clipboardKey = toolbarButton("▤", "Open clipboard and pinned snippets") {
            clipboardKey?.let(::showClipboardMenu)
        }
        toolbar.addView(clipboardKey, LinearLayout.LayoutParams(dp(42), dp(38)))
        microphoneKey = toolbarButton("🎙", "Start dictation") {
            Toast.makeText(this, "Dictation is not available yet.", Toast.LENGTH_SHORT).show()
        }
        toolbar.addView(microphoneKey, LinearLayout.LayoutParams(dp(42), dp(38)))
        suggestionStrip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER
            contentDescription = "Typing suggestions"
            isFocusable = false
        }
        toolbar.addView(
            suggestionStrip,
            LinearLayout.LayoutParams(0, dp(38), 1f),
        )
        languageKey = toolbarButton("🌐", "Select input language") {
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
        requestSuggestions()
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
                lastCommittedWord = null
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
        suggestionsDismissed = false
        requestSuggestions()
    }

    private fun commitSeparator(value: String) {
        val connection = currentInputConnection ?: return
        // commitText replaces an active composing region. Finish it first so Space/punctuation
        // is appended after the word instead of replacing the word with the separator. Call the
        // platform even when our local tracker is empty: the editor may still own a composing span.
        rememberComposingWord()
        finishTrackedComposition()
        connection.commitText(value, 1)
        shifted = true
        suggestionsDismissed = false
        refreshInputState()
        requestSuggestions()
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
            suggestionsDismissed = false
            requestSuggestions()
            return
        }

        // Code-point deletion avoids splitting surrogate pairs in editors that contain emoji.
        connection.deleteSurroundingTextInCodePoints(1, 0)
        lastCommittedWord = null
        suggestionsDismissed = false
        requestSuggestions()
    }

    private fun finishTrackedComposition() {
        // The editor can retain a composing span even if the local tracker was invalidated by
        // an asynchronous selection update. Always finalize the platform span before inserting
        // a different kind of text. Finalizing composition is not proof that the user committed
        // a word: focus changes, cursor movement and keyboard dismissal must not teach partial text.
        if (composing.isNotEmpty()) {
            val word = composing.toString()
            if (word.all(Char::isLetter)) lastCommittedWord = word
            else lastCommittedWord = null
        }
        currentInputConnection?.finishComposingText()
        composing.clear()
        suggestionController?.cancel()
        clearSuggestionViews()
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
        // The previous word is no longer a reliable phrase context once the caret moves.
        lastCommittedWord = null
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
        Log.d(TAG, "performEditorAction requested=$action connection=${connection != null}")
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
        lastCommittedWord = null
        shifted = true
        suggestionsDismissed = false
        refreshInputState()
        requestSuggestions()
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
            menu.add("Emoji")
            menu.add("Languages")
            menu.add("Keyboard settings")
            setOnMenuItemClickListener { item ->
                when (item.title.toString()) {
                    "Emoji" -> anchor.post { showEmojiMenu(anchor) }
                    "Languages" -> selectInputLanguage()
                    "Keyboard settings" -> openKeyboardSettings()
                }
                true
            }
            show()
        }
    }

    private fun showEmojiMenu(anchor: View) {
        PopupMenu(this, anchor).apply {
            listOf("😀", "😂", "🥲", "❤️", "👍", "🔥").forEach { emoji ->
                menu.add(emoji)
            }
            setOnMenuItemClickListener { item ->
                commitInsertedText(item.title.toString())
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

    private fun requestSuggestions() {
        if (sensitiveEditor || currentInputConnection == null) {
            suggestionController?.cancel()
            clearSuggestionViews()
            return
        }

        val subtypeLocale = (getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)
            ?.currentInputMethodSubtype
            ?.locale
            ?.takeIf(String::isNotBlank)
        val editorLocale = currentInputEditorInfo?.hintLocales
            ?.takeIf { !it.isEmpty }
            ?.get(0)
            ?.toLanguageTag()
        val localeTag = subtypeLocale ?: editorLocale ?: Locale.getDefault().toLanguageTag()
        // Do not leave a previous candidate tappable while a newer async result is pending.
        clearSuggestionViews()
        if (suggestionsDismissed) {
            Log.d(TAG, "suggestion request suppressed composingLength=${composing.length}")
            suggestionController?.cancel()
            clearSuggestionViews()
            return
        }

        suggestionController().request(
            composing = composing.toString(),
            previousWord = lastCommittedWord,
            localeTag = localeTag,
            sensitiveEditor = false,
        ) { suggestions ->
            renderSuggestions(suggestions)
        }
    }

    private fun suggestionController(): LocalSuggestionController =
        suggestionController ?: LocalSuggestionController(
            engine = LocalSuggestionEngine(),
            learningStore = keyboardLearningStore,
            callbackExecutor = ContextCompat.getMainExecutor(this),
        ).also { suggestionController = it }

    private fun renderSuggestions(suggestions: List<KeyboardSuggestion>) {
        val strip = suggestionStrip ?: return
        strip.removeAllViews()
        // A result may already have been posted to the main executor when the user dismisses
        // the row. Re-check the current UI policy at render time so that a queued callback
        // cannot resurrect candidates after the dismissal action.
        if (sensitiveEditor || suggestions.isEmpty() ||
            suggestionsDismissed
        ) {
            // Keep the accessible toolbar slot present even when it has no candidates.
            // The row is visually empty, while UIAutomator and accessibility retain its label.
            strip.visibility = View.VISIBLE
            return
        }
        strip.visibility = View.VISIBLE

        suggestions.take(3).forEach { suggestion ->
            val button = Button(this).apply {
                text = suggestion.text
                textSize = 11f
                isAllCaps = false
                minWidth = 0
                minimumWidth = 0
                minHeight = dp(34)
                minimumHeight = dp(34)
                setPadding(dp(3), 0, dp(3), 0)
                contentDescription = "Suggestion ${suggestion.text}"
                setOnClickListener { applySuggestion(suggestion) }
            }
            strip.addView(
                button,
                LinearLayout.LayoutParams(0, dp(34), 1f).apply {
                    setMargins(dp(1), 0, dp(1), 0)
                },
            )
        }
        strip.addView(
            Button(this).apply {
                text = "×"
                textSize = 16f
                isAllCaps = false
                minWidth = 0
                minimumWidth = 0
                minHeight = dp(34)
                minimumHeight = dp(34)
                setPadding(0, 0, 0, 0)
                contentDescription = "Dismiss suggestions"
                setOnClickListener {
                    Log.d(TAG, "suggestions dismissed composingLength=${composing.length}")
                    suggestionsDismissed = true
                    suggestionController?.cancel()
                    clearSuggestionViews()
                }
            },
            LinearLayout.LayoutParams(dp(28), dp(34)),
        )
    }

    private fun clearSuggestionViews() {
        suggestionStrip?.apply {
            // Detach candidate nodes from accessibility before removing them. UIAutomator can
            // otherwise retain a stale virtual node briefly after a dynamic child is detached.
            for (index in 0 until childCount) {
                getChildAt(index).apply {
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                    visibility = View.GONE
                }
            }
            removeAllViews()
            // Force the IME accessibility tree to discard detached candidate nodes immediately.
            sendAccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
            // Preserve the toolbar's stable accessible suggestion-strip node when empty.
            visibility = View.VISIBLE
        }
    }

    private fun applySuggestion(suggestion: KeyboardSuggestion) {
        if (sensitiveEditor) return
        val connection = currentInputConnection ?: return
        when (suggestion.kind) {
            SuggestionKind.COMPLETION,
            SuggestionKind.CORRECTION -> {
                if (composing.isEmpty()) return
                composing.clear()
                composing.append(suggestion.text)
                connection.setComposingText(composing.toString(), 1)
                suggestionsDismissed = false
                requestSuggestions()
            }
            SuggestionKind.NEXT_WORD -> {
                rememberComposingWord()
                finishTrackedComposition()
                connection.commitText(suggestion.text + " ", 1)
                lastCommittedWord = suggestion.text
                shifted = true
                suggestionsDismissed = false
                refreshInputState()
                requestSuggestions()
            }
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
        privacyStatus?.apply {
            text = if (sensitiveEditor) "🔒" else "◈"
            contentDescription = if (sensitiveEditor) {
                "Fluid Keyboard input privacy: sensitive"
            } else {
                "Fluid Keyboard input privacy: normal"
            }
        }
        clipboardKey?.visibility = if (sensitiveEditor) View.GONE else View.VISIBLE
        microphoneKey?.isEnabled = !sensitiveEditor
        suggestionStrip?.visibility = if (sensitiveEditor) View.GONE else View.VISIBLE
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
