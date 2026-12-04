package app.fluid.keyboard

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.inputmethodservice.InputMethodService
import android.text.InputType
import android.text.Editable
import android.text.TextWatcher
import android.util.Log
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.TouchDelegate
import android.view.KeyEvent
import android.view.GestureDetector
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodSubtype
import android.view.inputmethod.InputMethodManager
import android.view.textservice.SentenceSuggestionsInfo
import android.view.textservice.SpellCheckerSession
import android.view.textservice.SuggestionsInfo
import android.view.textservice.TextInfo
import android.view.textservice.TextServicesManager
import android.widget.Button
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.GridView
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import java.util.Locale

/**
 * First native Fluid IME shell.
 *
 * This service deliberately does not inspect surrounding text, collect typed content or log
 * keystrokes. Optional word learning submits only explicitly committed composing tokens to
 * Android's active spell-checker dictionary after opt-in. Clipboard text is read only after an
 * explicit user tap, and ordinary typing remains independent of Fluid Core/AI.
 */
class FluidKeyboardService : InputMethodService() {
    private companion object {
        const val TAG = "FluidKeyboard"
        const val MAX_CLIPBOARD_CHARACTERS = 8_192
        const val MAX_SELECTION_CONTEXT_CHARACTERS = 100_000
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
    private val pendingDictionaryWords = mutableMapOf<Int, String>()
    private var dictionarySequence = 0
    private var dictionaryLocaleTag: String? = null
    private var dictionarySession: SpellCheckerSession? = null
    private val dictionaryListener = object : SpellCheckerSession.SpellCheckerSessionListener {
        override fun onGetSuggestions(results: Array<out SuggestionsInfo>?) {
            results.orEmpty().forEach { result ->
                val word = synchronized(pendingDictionaryWords) {
                    pendingDictionaryWords.remove(result.sequence)
                } ?: return@forEach
                if (DictionaryLearningPolicy.isInDictionary(result.suggestionsAttributes)) {
                    keyboardLearningStore.remember(word, sensitiveEditor = false)
                }
            }
        }

        override fun onGetSentenceSuggestions(results: Array<out SentenceSuggestionsInfo>?) = Unit
    }
    private val clipboardHistoryStore: ClipboardHistoryStore by lazy {
        SharedPreferencesClipboardHistoryStore(applicationContext)
    }
    private val emojiRecentsStore: EmojiRecentsStore by lazy {
        SharedPreferencesEmojiRecentsStore(applicationContext)
    }
    /** Keeps emoji rendering current even when the device's system emoji font is old. */
    private val emojiTypeface: Typeface by lazy {
        Typeface.createFromAsset(assets, "NotoColorEmoji.ttf")
    }
    private val clipboardManager by lazy {
        getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    }
    private val clipboardChangedListener = ClipboardManager.OnPrimaryClipChangedListener {
        captureClipboardHistoryIfAllowed()
    }
    private val clipboardPreferences by lazy {
        getSharedPreferences(ClipboardHistoryPreferences.PREFERENCES_NAME, Context.MODE_PRIVATE)
    }
    private val clipboardPreferencesListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == ClipboardHistoryPreferences.KEY_ENABLED) syncClipboardHistoryListener()
    }
    private var clipboardListenerRegistered = false

    private var rootView: LinearLayout? = null
    private var keyboardRows: LinearLayout? = null
    private var panelView: LinearLayout? = null
    private var emojiRecentsEmptyView: TextView? = null
    private var privacyStatus: ImageView? = null
    private var clipboardKey: FrameLayout? = null
    private var microphoneKey: FrameLayout? = null
    private var suggestionStrip: LinearLayout? = null
    private var suggestionController: LocalSuggestionController? = null
    private var lastCommittedWord: String? = null
    private var suggestionsDismissed = false
    private var actionKey: Button? = null
    private var shiftKeyIcon: ImageView? = null
    private var selectionStart = -1
    private var selectionEnd = -1
    private val repeatHandler = Handler(Looper.getMainLooper())
    private val pickerHandler = Handler(Looper.getMainLooper())
    private var punctuationPicker: PopupWindow? = null
    private var punctuationPickerContent: LinearLayout? = null
    private var punctuationPickerBounds = Rect()
    private var punctuationPickerIndex = 0
    private var punctuationPickerTriggered = false
    private var pickerDownRawX = 0f
    private data class HorizontalPickerOption(
        val label: String,
        val description: String,
        val icon: Int? = null,
        val onSelected: () -> Unit,
    )
    private var activePickerOptions = listOf<HorizontalPickerOption>()
    private val punctuationPickerLongPress = Runnable {
        punctuationPickerTriggered = true
        activePickerAnchor?.let { showHorizontalOptionPicker(it, activePickerOptions) }
    }
    private var activePickerAnchor: View? = null
    private var repeatingDelete = false
    private val deleteRepeat = object : Runnable {
        override fun run() {
            if (!repeatingDelete) return
            deleteBackward()
            repeatHandler.postDelayed(this, DELETE_REPEAT_INTERVAL_MS)
        }
    }
    private var shifted = false
    private var shiftLocked = false
    private var capitalizationFlags = 0
    private var symbolsMode = false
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
        shifted = false
        shiftLocked = false
        capitalizationFlags = EditorCapitalization.flags(attribute.inputType)
        symbolsMode = false
        selectionStart = -1
        selectionEnd = -1
        stopDeleteRepeat()
        sensitiveEditor = EditorPrivacyPolicy.isSensitive(attribute)
        refreshDictionarySession()
        currentAction = attribute.imeOptions and EditorInfo.IME_MASK_ACTION
        rebuildKeyboardRows()
        updateShiftFromCursor()
        Log.d(TAG, "onStartInput action=$currentAction connection=${currentInputConnection != null}")
        refreshInputState()
    }

    override fun onStartInputView(info: EditorInfo, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        sensitiveEditor = EditorPrivacyPolicy.isSensitive(info)
        currentAction = info.imeOptions and EditorInfo.IME_MASK_ACTION
        capitalizationFlags = EditorCapitalization.flags(info.inputType)
        updateShiftFromCursor()
        Log.d(TAG, "onStartInputView action=$currentAction connection=${currentInputConnection != null}")
        clipboardPreferences.registerOnSharedPreferenceChangeListener(clipboardPreferencesListener)
        syncClipboardHistoryListener()
        requestSuggestions()
        refreshInputState()
    }

    override fun onCurrentInputMethodSubtypeChanged(newSubtype: InputMethodSubtype) {
        super.onCurrentInputMethodSubtypeChanged(newSubtype)
        requestSuggestions()
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        clipboardPreferences.unregisterOnSharedPreferenceChangeListener(clipboardPreferencesListener)
        unregisterClipboardHistoryListener()
        stopDeleteRepeat()
        finishTrackedComposition()
        lastCommittedWord = null
        suggestionController?.cancel()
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
        if (composing.isNotEmpty() &&
            candidatesStart >= 0 &&
            candidatesEnd >= candidatesStart
        ) {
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
        // Selection updates arrive after asynchronous editor changes such as Enter delivery.
        // Re-query here so sentence capitalization follows the new cursor without reading text.
        val previousShifted = shifted
        updateShiftFromCursor()
        if (shifted != previousShifted) refreshInputState()
    }

    override fun onFinishInput() {
        stopDeleteRepeat()
        suggestionController?.cancel()
        finishTrackedComposition()
        lastCommittedWord = null
        suggestionsDismissed = false
        clearSuggestionViews()
        sensitiveEditor = false
        currentAction = EditorInfo.IME_ACTION_UNSPECIFIED
        capitalizationFlags = 0
        super.onFinishInput()
    }

    override fun onDestroy() {
        dictionarySession?.close()
        dictionarySession = null
        synchronized(pendingDictionaryWords) { pendingDictionaryWords.clear() }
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
            setBackgroundColor(keyboardColor(R.color.keyboard_surface))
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
        privacyStatus = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = "Fluid Keyboard input privacy: normal"
        }
        toolbar.addView(
            privacyStatus,
            LinearLayout.LayoutParams(dp(32), dp(38)),
        )
        microphoneKey = toolbarIconButton(R.drawable.ic_microphone, "Start dictation") {
            Toast.makeText(this, "Dictation is not available yet.", Toast.LENGTH_SHORT).show()
        }
        toolbar.addView(microphoneKey, LinearLayout.LayoutParams(dp(42), dp(38)))
        suggestionStrip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER
            minimumHeight = dp(38)
            contentDescription = "Typing suggestions"
            isFocusable = false
        }
        toolbar.addView(
            suggestionStrip,
            LinearLayout.LayoutParams(0, dp(38), 1f),
        )
        clipboardKey = toolbarIconButton(R.drawable.ic_clipboard, "Open clipboard") {
            showClipboardPanel()
        }
        toolbar.addView(selectionIconButton(), LinearLayout.LayoutParams(dp(42), dp(38)))
        toolbar.addView(clipboardKey, LinearLayout.LayoutParams(dp(42), dp(38)))
        root.addView(
            toolbar,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ),
        )

        keyboardRows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(keyboardRows, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ))
        panelView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(keyboardColor(R.color.keyboard_panel_surface))
            visibility = View.GONE
        }
        root.addView(panelView, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ))
        rebuildKeyboardRows()

        refreshInputState()
        requestSuggestions()
        return root
    }

    private fun rebuildKeyboardRows() {
        val rows = keyboardRows ?: return
        rows.removeAllViews()
        if (symbolsMode) {
            rows.addView(keyRow(arrayOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0")))
            rows.addView(keyRow(arrayOf("@", "#", "$", "_", "&", "-", "+", "(", ")", "/")))
            rows.addView(keyRow(arrayOf("=", "\\", "<", "*", "\"", "'", ":", ";", "!", "?")))
            rows.addView(keyRow(
                arrayOf("ABC", "Context", "Space", "Delete", "Enter"),
                floatArrayOf(1f, 1f, 2.8f, 1f, 1f),
            ))
        } else {
            rows.addView(keyRow(arrayOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0")))
            rows.addView(keyRow("qwertyuiop".map(Char::toString).toTypedArray()))
            rows.addView(keyRow("asdfghjkl".map(Char::toString).toTypedArray()))
            rows.addView(keyRow(arrayOf("Shift", "z", "x", "c", "v", "b", "n", "m", "Delete")))
            rows.addView(keyRow(
                arrayOf("?123", "Context", "←", "Space", "→", "Enter"),
                floatArrayOf(1f, 1f, 1f, 2.8f, 1f, 1f),
            ))
        }
        refreshInputState()
    }

    private fun keyRow(labels: Array<String>, weights: FloatArray? = null): LinearLayout {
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
                    "Shift", "Delete", "Select", "Enter", "Language", "Context" -> 10f
                    else -> 15f
                }
                isAllCaps = false
                setTextColor(keyboardColor(R.color.keyboard_foreground))
                minWidth = 0
                minimumWidth = 0
                minHeight = 0
                minimumHeight = 0
                setPadding(dp(1), 0, dp(1), 0)
                contentDescription = when (label) {
                    "?123" -> "Switch to numbers and symbols"
                    "ABC" -> "Switch to letters"
                    "Delete" -> "Delete previous character"
                    "Select" -> "Select word; double-tap to select from start; hold to select all"
                    "Context" -> "Tap to open emoji; hold and slide to choose emoji, settings, or language"
                    "Space" -> "Space"
                    "Shift" -> "Toggle uppercase"
                    "Enter" -> actionLabel()
                    "Language" -> "Select input language"
                    "←" -> "Move cursor left; hold to insert comma"
                    "→" -> "Move cursor right; hold to insert period"
                    else -> label
                }
                if (label == "?123") {
                    setOnClickListener {
                        symbolsMode = true
                        rebuildKeyboardRows()
                    }
                } else if (label == "ABC") {
                    setOnClickListener {
                        symbolsMode = false
                        rebuildKeyboardRows()
                    }
                } else if (label == "Select") {
                    val selectionGestures = GestureDetector(
                        this@FluidKeyboardService,
                        object : GestureDetector.SimpleOnGestureListener() {
                            override fun onDown(event: MotionEvent): Boolean = true

                            override fun onSingleTapConfirmed(event: MotionEvent): Boolean {
                                selectWordAtCursor(includeTextBefore = false)
                                return true
                            }

                            override fun onDoubleTap(event: MotionEvent): Boolean {
                                selectWordAtCursor(includeTextBefore = true)
                                return true
                            }

                            override fun onLongPress(event: MotionEvent) {
                                selectAllWrittenText()
                            }
                        },
                    )
                    setOnTouchListener { view, event ->
                        selectionGestures.onTouchEvent(event).also {
                            if (event.actionMasked == MotionEvent.ACTION_DOWN) view.isPressed = true
                            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                                view.isPressed = false
                            }
                        }
                    }
                } else if (label == "Context") {
                    setOnTouchListener { view, event ->
                        when (event.actionMasked) {
                            MotionEvent.ACTION_DOWN -> {
                                activePickerAnchor = view
                                activePickerOptions = contextPickerOptions()
                                punctuationPickerTriggered = false
                                pickerDownRawX = event.rawX
                                view.isPressed = true
                                pickerHandler.removeCallbacks(punctuationPickerLongPress)
                                pickerHandler.postDelayed(punctuationPickerLongPress, 360L)
                                true
                            }
                            MotionEvent.ACTION_MOVE -> {
                                if (punctuationPicker != null && kotlin.math.abs(event.rawX - pickerDownRawX) > dp(8)) {
                                    updateHorizontalOptionPicker(event.rawX)
                                }
                                true
                            }
                            MotionEvent.ACTION_UP -> {
                                pickerHandler.removeCallbacks(punctuationPickerLongPress)
                                view.isPressed = false
                                if (punctuationPickerTriggered) {
                                    val selected = activePickerOptions.getOrNull(punctuationPickerIndex)
                                    dismissHorizontalOptionPicker()
                                    selected?.onSelected?.invoke()
                                } else {
                                    showEmojiPanel()
                                }
                                activePickerAnchor = null
                                true
                            }
                            MotionEvent.ACTION_CANCEL -> {
                                pickerHandler.removeCallbacks(punctuationPickerLongPress)
                                view.isPressed = false
                                dismissHorizontalOptionPicker()
                                activePickerAnchor = null
                                true
                            }
                            else -> true
                        }
                    }
                } else if (label == "Shift") {
                    setOnClickListener {
                        if (shiftLocked) {
                            shiftLocked = false
                            shifted = true
                        } else {
                            shifted = !shifted
                        }
                        refreshInputState()
                    }
                    setOnLongClickListener {
                        shiftLocked = !shiftLocked
                        shifted = shiftLocked
                        refreshInputState()
                        true
                    }
                } else if (label == "←" || label == "→") {
                    setOnClickListener { handleKey(label) }
                    setOnLongClickListener {
                        commitSeparator(if (label == "←") "," else ".")
                        true
                    }
                } else {
                    setOnClickListener { handleKey(label) }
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
            }
            // Use one shared key shell for text and icon keys. This avoids Android's
            // default Button background insets making modifier keys look wider/narrower.
            val weight = weights?.getOrNull(row.childCount) ?: if (label == "Space") 1.65f else 1f
            val icon = when (label) {
                "Delete" -> R.drawable.ic_backspace
                "Select" -> R.drawable.ic_select
                "Language" -> R.drawable.ic_language
                "Enter" -> R.drawable.ic_enter
                "Shift" -> R.drawable.ic_shift
                "Context" -> R.drawable.ic_multicontext
                else -> 0
            }
            val keyView: View = FrameLayout(this).apply {
                background = null
                button.background = keyboardKeyBackground()
                button.backgroundTintList = null
                button.foreground = null
                button.elevation = 0f
                button.stateListAnimator = null
                button.isFocusable = false
                button.isFocusableInTouchMode = false
                addView(button, FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT,
                ).apply { setMargins(dp(4), dp(2), dp(4), dp(2)) })
                if (icon != 0) {
                    val iconView = ImageView(this@FluidKeyboardService).apply {
                        setImageResource(icon)
                        scaleType = ImageView.ScaleType.FIT_CENTER
                        imageTintList = android.content.res.ColorStateList.valueOf(
                            keyboardColor(R.color.keyboard_icon_foreground),
                        )
                        isClickable = false
                        isFocusable = false
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                        elevation = dp(8).toFloat()
                    }
                    if (label == "Shift") shiftKeyIcon = iconView
                    val iconSize = if (label == "Context") dp(30) else dp(20)
                    addView(iconView, FrameLayout.LayoutParams(iconSize, iconSize, android.view.Gravity.CENTER))
                }
                if (label == "←" || label == "→") {
                    addView(TextView(this@FluidKeyboardService).apply {
                        text = if (label == "←") "," else "."
                        textSize = 9f
                        gravity = android.view.Gravity.CENTER
                        setTextColor(keyboardColor(R.color.keyboard_secondary_foreground))
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                        isClickable = false
                        isFocusable = false
                    }, FrameLayout.LayoutParams(
                        dp(12), dp(12), android.view.Gravity.TOP or android.view.Gravity.END,
                    ).apply {
                        topMargin = dp(1)
                        marginEnd = dp(4)
                    })
                }
            }
            row.addView(
                keyView,
                LinearLayout.LayoutParams(0, dp(44), weight).apply {
                    setMargins(dp(1), 0, dp(1), 0)
                },
            )
            val hitAreaLayoutListener = object : View.OnLayoutChangeListener {
                override fun onLayoutChange(
                    view: View,
                    left: Int,
                    top: Int,
                    right: Int,
                    bottom: Int,
                    oldLeft: Int,
                    oldTop: Int,
                    oldRight: Int,
                    oldBottom: Int,
                ) {
                    if (right <= left || bottom <= top) return
                    view.touchDelegate = TouchDelegate(Rect(0, 0, right - left, bottom - top), button)
                    view.removeOnLayoutChangeListener(this)
                }
            }
            keyView.addOnLayoutChangeListener(hitAreaLayoutListener)
            if (label == "Enter") actionKey = button
        }
        return row
    }

    private fun keyboardColor(resourceId: Int): Int = ContextCompat.getColor(this, resourceId)

    private fun keyboardKeyBackground(): StateListDrawable {
        fun shape(fill: Int) = GradientDrawable().apply {
            setColor(keyboardColor(fill))
            cornerRadius = dp(3).toFloat()
            setStroke(dp(1), keyboardColor(R.color.keyboard_key_border))
        }
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), shape(R.color.keyboard_key_pressed))
            addState(intArrayOf(), shape(R.color.keyboard_key_surface))
        }
    }

    private fun keyboardToolbarBackground(): StateListDrawable {
        fun shape(fill: Int) = GradientDrawable().apply {
            setColor(keyboardColor(fill))
            cornerRadius = dp(8).toFloat()
        }
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), shape(R.color.keyboard_key_pressed))
            addState(intArrayOf(), shape(android.R.color.transparent))
        }
    }

    private fun selectionIconButton(): FrameLayout = FrameLayout(this).apply {
        background = keyboardToolbarBackground()
        foreground = null
        stateListAnimator = null
        contentDescription = "Select word; double-tap to select from start; hold to select all"
        isClickable = true
        isFocusable = true
        addView(ImageView(this@FluidKeyboardService).apply {
            setImageResource(R.drawable.ic_select)
            scaleType = ImageView.ScaleType.FIT_CENTER
            imageTintList = android.content.res.ColorStateList.valueOf(
                keyboardColor(R.color.keyboard_icon_foreground),
            )
            isClickable = false
            isFocusable = false
        }, FrameLayout.LayoutParams(dp(22), dp(22), android.view.Gravity.CENTER))
        val gestures = GestureDetector(
            this@FluidKeyboardService,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onDown(event: MotionEvent): Boolean = true
                override fun onSingleTapConfirmed(event: MotionEvent): Boolean {
                    selectWordAtCursor(includeTextBefore = false)
                    return true
                }
                override fun onDoubleTap(event: MotionEvent): Boolean {
                    selectWordAtCursor(includeTextBefore = true)
                    return true
                }
                override fun onLongPress(event: MotionEvent) {
                    selectAllWrittenText()
                }
            },
        )
        setOnTouchListener { view, event ->
            gestures.onTouchEvent(event).also {
                if (event.actionMasked == MotionEvent.ACTION_DOWN) view.isPressed = true
                if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                    view.isPressed = false
                }
            }
        }
    }

    private fun handleKey(label: String) {
        when (label) {
            "Shift" -> {
                shifted = !shifted
                shiftLocked = false
                refreshInputState()
            }
            "Delete" -> deleteBackward()
            "Space" -> commitSeparator(" ")
            "ABC" -> {
                symbolsMode = false
                rebuildKeyboardRows()
            }
            "Enter" -> {
                Log.d(TAG, "action key clicked action=$currentAction connection=${currentInputConnection != null}")
                performEditorAction()
            }
            "Language" -> selectInputLanguage()
            "←" -> moveCursor(KeyEvent.KEYCODE_DPAD_LEFT)
            "→" -> moveCursor(KeyEvent.KEYCODE_DPAD_RIGHT)
            "Select" -> selectAllWrittenText()
            else -> {
                if (label.length == 1) {
                    val character = if (shifted) label.uppercase() else label.lowercase()
                    appendComposing(character)
                    updateShiftFromCursor()
                    refreshInputState()
                }
            }
        }
    }

    /** Respect the focused editor's capitalization mode; spaces are not sentence boundaries. */
    private fun updateShiftFromCursor() {
        if (shiftLocked) {
            shifted = true
            return
        }
        val cursorCapsMode = if (capitalizationFlags == 0) {
            0
        } else {
            currentInputConnection?.getCursorCapsMode(capitalizationFlags) ?: 0
        }
        shifted = EditorCapitalization.shouldShift(capitalizationFlags, cursorCapsMode)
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
        val committedWord = composing.toString()
        rememberComposingWord()
        finishTrackedComposition()
        if (committedWord.isNotEmpty()) {
            lastCommittedWord = committedWord.takeIf { it.all(Char::isLetter) }
        }
        connection.commitText(value, 1)
        updateShiftFromCursor()
        suggestionsDismissed = false
        refreshInputState()
        requestSuggestions()
    }

    private fun deleteBackward() {
        val connection = currentInputConnection ?: return
        if (EditorSelection.hasSelection(selectionStart, selectionEnd)) {
            // Let the editor handle deletion of its active selection. This avoids reading
            // selected text into the IME and preserves editor-specific selection semantics.
            sendDeleteKey(connection)
            lastCommittedWord = null
            suggestionsDismissed = false
            requestSuggestions()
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
        currentInputConnection?.finishComposingText()
        composing.clear()
        suggestionController?.cancel()
        clearSuggestionViews()
    }

    /** Learn only one normalized candidate word when the user opted in. */
    private fun rememberComposingWord() {
        if (composing.isEmpty()) return
        if (sensitiveEditor || !keyboardLearningStore.isEnabled()) return
        if (dictionarySession == null) refreshDictionarySession()
        val word = composing.toString()
        val session = dictionarySession ?: return
        val sequence = synchronized(pendingDictionaryWords) {
            if (pendingDictionaryWords.size >= 64) {
                pendingDictionaryWords.keys.firstOrNull()?.let(pendingDictionaryWords::remove)
            }
            (++dictionarySequence).also { pendingDictionaryWords[it] = word }
        }
        runCatching { session.getSuggestions(arrayOf(TextInfo(word, 0, sequence)), 1, false) }
            .onFailure {
                synchronized(pendingDictionaryWords) { pendingDictionaryWords.remove(sequence) }
            }
    }

    /** Use the active Android spell-checker dictionary; never learn an unchecked token. */
    private fun refreshDictionarySession() {
        if (sensitiveEditor || !keyboardLearningStore.isEnabled()) return
        val subtypeLocale = (getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)
            ?.currentInputMethodSubtype?.locale.orEmpty()
        val localeTag = subtypeLocale.ifBlank { Locale.getDefault().toLanguageTag() }
        if (dictionarySession != null && dictionaryLocaleTag == localeTag) return
        dictionarySession?.close()
        dictionarySession = null
        synchronized(pendingDictionaryWords) { pendingDictionaryWords.clear() }
        dictionaryLocaleTag = localeTag
        val locale = Locale.forLanguageTag(localeTag.replace('_', '-'))
        val manager = getSystemService(Context.TEXT_SERVICES_MANAGER_SERVICE) as? TextServicesManager
            ?: return
        dictionarySession = runCatching {
            manager.newSpellCheckerSession(null, locale, dictionaryListener, true)
        }.getOrNull()
    }

    private fun moveCursor(keyCode: Int) {
        finishTrackedComposition()
        lastCommittedWord = null
        val connection = currentInputConnection ?: return
        connection.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        connection.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
        requestSuggestions()
    }

    /**
     * Selection is an explicit user action. Read only the bounded text around the cursor,
     * immediately calculate offsets, and never retain or log the returned editor text.
     * Sensitive/password editors are deliberately excluded.
     */
    private fun selectWordAtCursor(includeTextBefore: Boolean) {
        if (sensitiveEditor) return
        finishTrackedComposition()
        lastCommittedWord = null
        val connection = currentInputConnection ?: return
        val before = connection.getTextBeforeCursor(MAX_SELECTION_CONTEXT_CHARACTERS, 0)?.toString() ?: return
        val after = connection.getTextAfterCursor(MAX_SELECTION_CONTEXT_CHARACTERS, 0)?.toString() ?: return
        val range = EditorWordSelection.range(before, after) ?: return
        val cursor = selectionEnd.takeIf { it >= 0 } ?: return
        val start = if (includeTextBefore) 0 else cursor + range.first
        connection.setSelection(start, cursor + range.second)
    }

    private fun selectAllWrittenText() {
        finishTrackedComposition()
        lastCommittedWord = null
        currentInputConnection?.performContextMenuAction(android.R.id.selectAll)
    }

    private fun performEditorAction() {
        val connection = currentInputConnection
        if (connection == null) return
        finishTrackedComposition()
        lastCommittedWord = null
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
            updateShiftFromCursor()
            refreshInputState()
        }
    }

    private fun toolbarIconButton(
        icon: Int,
        description: String,
        onClick: () -> Unit,
    ): FrameLayout = FrameLayout(this).apply {
        background = keyboardToolbarBackground()
        contentDescription = description
        isClickable = true
        isFocusable = true
        setOnClickListener { onClick() }
        addView(ImageView(this@FluidKeyboardService).apply {
            setImageResource(icon)
            scaleType = ImageView.ScaleType.FIT_CENTER
            imageTintList = android.content.res.ColorStateList.valueOf(
                keyboardColor(R.color.keyboard_icon_foreground),
            )
            isClickable = false
            isFocusable = false
        }, FrameLayout.LayoutParams(dp(22), dp(22), android.view.Gravity.CENTER))
    }

    private fun showClipboardMenu(anchor: View) {
        showClipboardPanel()
    }

    private fun showClipboardPanel() {
        if (sensitiveEditor) return
        val panel = panelView ?: return
        keyboardRows?.visibility = View.GONE
        rootView?.getChildAt(0)?.visibility = View.GONE
        panel.removeAllViews()
        panel.visibility = View.VISIBLE
        panel.minimumHeight = dp(300)

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
        }
        header.addView(panelAction("‹", "Back to keyboard") { closeKeyboardPanel() },
            LinearLayout.LayoutParams(dp(48), dp(44)))
        header.addView(TextView(this).apply {
            text = "Clipboard"
            textSize = 18f
            setTextColor(keyboardColor(R.color.keyboard_foreground))
            gravity = android.view.Gravity.CENTER_VERTICAL
        }, LinearLayout.LayoutParams(0, dp(44), 1f))
        header.addView(panelAction("Pin", "Pin current clipboard") {
            pinClipboardText()
            showClipboardPanel()
        }, LinearLayout.LayoutParams(dp(56), dp(44)))
        header.addView(panelAction("Edit", "Manage pinned snippets") {
            openPinnedSnippetManager()
        }, LinearLayout.LayoutParams(dp(56), dp(44)))
        panel.addView(header)
        panel.addView(panelSectionTitle(if (clipboardHistoryStore.isEnabled()) "Clipboard history" else "Current clipboard"))

        val grid = GridLayout(this).apply { columnCount = 2 }
        val history = if (clipboardHistoryStore.isEnabled()) clipboardHistoryStore.list() else emptyList()
        val current = readClipboardText()
        val entries = buildList {
            history.forEach { add(it.text) }
            if (current != null && history.none { it.text == current }) add(current)
        }
        entries.forEachIndexed { index, text ->
            grid.addView(clipboardCard(if (index == 0) "Latest" else "Copied text", text) {
                commitInsertedText(text)
                closeKeyboardPanel()
            },
                GridLayout.LayoutParams().apply {
                    width = 0
                    height = dp(88)
                    columnSpec = GridLayout.spec(index % 2, 1f)
                    setMargins(dp(3), dp(3), dp(3), dp(3))
                })
        }
        val snippets = pinnedSnippetStore.list()
        snippets.forEachIndexed { index, snippet ->
            grid.addView(clipboardCard(snippet.title, snippet.text) {
                commitInsertedText(snippet.text)
                closeKeyboardPanel()
            }, GridLayout.LayoutParams().apply {
                width = 0
                height = dp(88)
                    columnSpec = GridLayout.spec((index + entries.size) % 2, 1f)
                setMargins(dp(3), dp(3), dp(3), dp(3))
            })
        }
        if (entries.isEmpty() && snippets.isEmpty()) {
            panel.addView(TextView(this).apply {
                text = if (clipboardHistoryStore.isEnabled()) {
                    "No clipboard items yet. Copy text while Fluid Keyboard is open to save it here."
                } else {
                    "Clipboard history is off. You can enable it in Personalization & privacy."
                }
                textSize = 14f
                setTextColor(keyboardColor(R.color.keyboard_secondary_foreground))
                setPadding(dp(16), dp(12), dp(16), dp(12))
            })
        } else {
            val scroll = ScrollView(this).apply { isFillViewport = true }
            scroll.addView(grid)
            panel.addView(scroll, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(236)))
        }
    }

    private fun showEmojiPanel() {
        if (sensitiveEditor) return
        val panel = panelView ?: return
        keyboardRows?.visibility = View.GONE
        rootView?.getChildAt(0)?.visibility = View.GONE
        panel.removeAllViews()
        panel.visibility = View.VISIBLE
        panel.minimumHeight = dp(300)

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
        }
        header.addView(panelAction("‹", "Back to keyboard") { closeKeyboardPanel() },
            LinearLayout.LayoutParams(dp(48), dp(44)))
        header.addView(EditText(this).apply {
            hint = "Search emoji"
            setSingleLine(true)
            textSize = 14f
            setTextColor(keyboardColor(R.color.keyboard_foreground))
            setHintTextColor(keyboardColor(R.color.keyboard_hint_foreground))
            background = null
            contentDescription = "Search emoji"
        }, LinearLayout.LayoutParams(0, dp(44), 1f).apply {
            setMargins(dp(4), 0, dp(12), 0)
        })
        panel.addView(header)

        val emojiGroups = loadEmojiGroups()
        val categoryBar = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            contentDescription = "Emoji categories"
        }
        val categories = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        categoryBar.addView(categories)
        panel.addView(categoryBar)
        val grid = GridView(this).apply {
            numColumns = 8
            horizontalSpacing = dp(1)
            verticalSpacing = dp(1)
            stretchMode = GridView.STRETCH_COLUMN_WIDTH
            isVerticalScrollBarEnabled = false
        }
        panel.addView(grid, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(246)))

        fun renderEmojis(group: String?) {
            val values = when (group) {
                "Recents" -> emojiRecentsStore.list().map { recent ->
                    emojiGroups.values.flatten().firstOrNull { it.value == recent }
                        ?: EmojiEntry(recent, "recently used")
                }
                null -> emojiGroups.values.flatten()
                else -> emojiGroups[group].orEmpty()
            }
            grid.contentDescription = "Emoji grid containing ${values.size} emoji options"
            if (group == "Recents" && values.isEmpty()) {
                grid.visibility = View.GONE
                val emptyRecents = TextView(this).apply {
                    text = if (emojiRecentsStore.isEnabled()) {
                        "No recent emoji yet. Insert an emoji to see it here."
                    } else {
                        "Emoji recents are off. Enable them in Personalization & privacy."
                    }
                    textSize = 13f
                    setTextColor(keyboardColor(R.color.keyboard_secondary_foreground))
                    setPadding(dp(16), dp(12), dp(16), dp(12))
                }
                (grid.parent as? LinearLayout)?.let { parent ->
                    emojiRecentsEmptyView?.let(parent::removeView)
                    parent.addView(emptyRecents, parent.indexOfChild(grid) + 1,
                        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(246)))
                    emojiRecentsEmptyView = emptyRecents
                }
            } else {
                grid.visibility = View.VISIBLE
                (grid.parent as? LinearLayout)?.let { parent ->
                    emojiRecentsEmptyView?.let(parent::removeView)
                    emojiRecentsEmptyView = null
                }
                grid.adapter = emojiGridAdapter(values)
            }
        }
        categories.addView(
            emojiCategoryAction("All", "All emoji", R.drawable.ic_emoji_category_all) { renderEmojis(null) },
            LinearLayout.LayoutParams(dp(76), dp(56)),
        )
        categories.addView(
            emojiCategoryAction("Recents", "Recently used emoji", R.drawable.ic_emoji_category_recents) {
                renderEmojis("Recents")
            },
            LinearLayout.LayoutParams(dp(84), dp(56)),
        )
        val categoryIcons = mapOf(
            "Smileys" to R.drawable.ic_emoji_category_smileys,
            "People" to R.drawable.ic_emoji_category_people,
            "Nature" to R.drawable.ic_emoji_category_nature,
            "Food" to R.drawable.ic_emoji_category_food,
            "Travel" to R.drawable.ic_emoji_category_travel,
            "Activities" to R.drawable.ic_emoji_category_activities,
            "Objects" to R.drawable.ic_emoji_category_objects,
            "Symbols" to R.drawable.ic_emoji_category_symbols,
            "Flags" to R.drawable.ic_emoji_category_flags,
        )
        emojiGroups.keys.forEach { group ->
            categories.addView(
                emojiCategoryAction(group, "$group emoji", categoryIcons.getValue(group)) {
                    renderEmojis(group)
                },
                LinearLayout.LayoutParams(dp(84), dp(56)),
            )
        }
        renderEmojis(null)
        val search = header.getChildAt(1) as EditText
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val query = s?.toString()?.trim().orEmpty()
                val matches = emojiGroups.values.flatten().filter { entry ->
                    entry.name.contains(query, ignoreCase = true) || entry.value == query
                }.distinctBy(EmojiEntry::value)
                if (query.isNotEmpty()) {
                    grid.visibility = View.VISIBLE
                    grid.adapter = emojiGridAdapter(matches)
                } else renderEmojis(null)
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })
    }

    private fun closeKeyboardPanel() {
        panelView?.visibility = View.GONE
        keyboardRows?.visibility = View.VISIBLE
        rootView?.getChildAt(0)?.visibility = View.VISIBLE
    }

    private fun panelAction(label: String, description: String, action: () -> Unit): TextView =
        TextView(this).apply {
            text = label
            textSize = 14f
            gravity = android.view.Gravity.CENTER
            setTextColor(keyboardColor(R.color.keyboard_foreground))
            background = keyboardToolbarBackground()
            contentDescription = description
            isClickable = true
            isFocusable = true
            setOnClickListener { action() }
        }


    private fun emojiCategoryAction(
        label: String,
        description: String,
        icon: Int,
        action: () -> Unit,
    ): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = android.view.Gravity.CENTER
        background = keyboardToolbarBackground()
        isClickable = true
        isFocusable = true
        contentDescription = description
        addView(ImageView(this@FluidKeyboardService).apply {
            setImageResource(icon)
            scaleType = ImageView.ScaleType.FIT_CENTER
            imageTintList = android.content.res.ColorStateList.valueOf(
                keyboardColor(R.color.keyboard_icon_foreground),
            )
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(dp(20), dp(20)))
        addView(TextView(this@FluidKeyboardService).apply {
            text = label
            textSize = 10f
            gravity = android.view.Gravity.CENTER
            setTextColor(keyboardColor(R.color.keyboard_foreground))
            isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(22),
        ))
        setOnClickListener { action() }
    }

    private data class EmojiEntry(val value: String, val name: String)

    /** Load the complete fully-qualified Unicode Emoji 17.0 inventory from the bundled data file. */
    private fun loadEmojiGroups(): LinkedHashMap<String, List<EmojiEntry>> {
        val groupNames = mapOf(
            "Smileys & Emotion" to "Smileys",
            "People & Body" to "People",
            "Animals & Nature" to "Nature",
            "Food & Drink" to "Food",
            "Travel & Places" to "Travel",
            "Activities" to "Activities",
            "Objects" to "Objects",
            "Symbols" to "Symbols",
            "Flags" to "Flags",
        )
        val groups = linkedMapOf<String, MutableList<EmojiEntry>>()
        var currentGroup: String? = null
        assets.open("emoji-test.txt").bufferedReader().useLines { lines ->
            lines.forEach { line ->
                if (line.startsWith("# group: ")) {
                    currentGroup = groupNames[line.removePrefix("# group: ").trim()]
                    currentGroup?.let { groups.getOrPut(it) { mutableListOf() } }
                    return@forEach
                }
                if (line.isBlank() || line.startsWith("#")) return@forEach
                val group = currentGroup ?: return@forEach
                val fields = line.split(';', limit = 2)
                if (fields.size != 2 || fields[1].substringBefore('#').trim() != "fully-qualified") {
                    return@forEach
                }
                val codePoints = fields[0].trim().split(Regex("\\s+"))
                val emoji = codePoints.joinToString("") { codePoint ->
                    String(Character.toChars(codePoint.toInt(16)))
                }
                val annotation = fields[1].substringAfter('#', "").trim()
                val name = annotation.substringAfter(' ', annotation)
                    .replace(Regex("^E[0-9]+(?:\\.[0-9]+)?\\s+"), "")
                    .trim()
                groups.getValue(group).add(EmojiEntry(emoji, name.ifBlank { "emoji" }))
            }
        }
        return LinkedHashMap(groups.mapValues { (_, entries) -> entries.toList() })
    }

    /** Recycles visible emoji cells instead of creating thousands of views at panel-open time. */
    private fun emojiGridAdapter(entries: List<EmojiEntry>): BaseAdapter = object : BaseAdapter() {
        override fun getCount(): Int = entries.size
        override fun getItem(position: Int): EmojiEntry = entries[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, recycled: View?, parent: android.view.ViewGroup): View {
            val cell = (recycled as? TextView) ?: TextView(this@FluidKeyboardService).apply {
                textSize = 25f
                gravity = android.view.Gravity.CENTER
                background = keyboardToolbarBackground()
                isFocusable = true
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
                layoutParams = AbsListView.LayoutParams(
                    AbsListView.LayoutParams.MATCH_PARENT,
                    dp(48),
                )
            }
            val entry = entries[position]
            cell.text = entry.value
            cell.typeface = emojiTypeface
            cell.contentDescription = "Insert emoji"
            cell.setOnClickListener {
                if (!sensitiveEditor) emojiRecentsStore.add(entry.value)
                commitInsertedText(entry.value)
                closeKeyboardPanel()
            }
            return cell
        }
    }

    private fun panelSectionTitle(label: String): TextView = TextView(this).apply {
        text = label
        textSize = 13f
        setTextColor(keyboardColor(R.color.keyboard_secondary_foreground))
        setPadding(dp(8), dp(8), dp(8), dp(4))
    }

    private fun clipboardCard(title: String, value: String, action: () -> Unit): TextView =
        TextView(this).apply {
            text = value.replace(Regex("\\s+"), " ").take(100)
            textSize = 14f
            setTextColor(keyboardColor(R.color.keyboard_foreground))
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
            contentDescription = "Paste $title"
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(keyboardColor(R.color.keyboard_panel_card))
                cornerRadius = dp(10).toFloat()
            }
            setOnClickListener { action() }
        }

    private fun readClipboardText(): String? {
        // Manual reads happen only after the user opens the clipboard panel or chooses Pin.
        val item = clipboardManager.primaryClip
            ?.takeIf { it.itemCount > 0 }
            ?.getItemAt(0)
        val text = item?.text?.toString()
        return when {
            text.isNullOrEmpty() -> null
            text.length > MAX_CLIPBOARD_CHARACTERS -> null
            else -> text
        }
    }

    private fun syncClipboardHistoryListener() {
        val shouldListen = clipboardHistoryStore.isEnabled() && !sensitiveEditor
        if (shouldListen && !clipboardListenerRegistered) {
            clipboardManager.addPrimaryClipChangedListener(clipboardChangedListener)
            clipboardListenerRegistered = true
        } else if (!shouldListen) {
            unregisterClipboardHistoryListener()
        }
    }

    private fun unregisterClipboardHistoryListener() {
        if (!clipboardListenerRegistered) return
        clipboardManager.removePrimaryClipChangedListener(clipboardChangedListener)
        clipboardListenerRegistered = false
    }

    private fun captureClipboardHistoryIfAllowed() {
        if (sensitiveEditor || !clipboardHistoryStore.isEnabled()) return
        val text = readClipboardText() ?: return
        clipboardHistoryStore.add(text)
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
        suggestionsDismissed = false
        updateShiftFromCursor()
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

    private fun contextPickerOptions() = listOf(
        HorizontalPickerOption("Emojis", "Emojis", R.drawable.ic_smiley) { showEmojiPanel() },
        HorizontalPickerOption("Settings", "Settings", R.drawable.ic_settings) { openKeyboardSettings() },
        HorizontalPickerOption("Language", "Language", R.drawable.ic_language) { selectInputLanguage() },
    )

    /** A compact Gboard-style picker: hold the modifier, slide to an option, release to commit. */
    private fun showHorizontalOptionPicker(anchor: View, options: List<HorizontalPickerOption>) {
        if (options.isEmpty()) return
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER
            setPadding(dp(3), dp(3), dp(3), dp(3))
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(keyboardColor(R.color.keyboard_picker_surface))
                cornerRadius = dp(9).toFloat()
                setStroke(dp(1), keyboardColor(R.color.keyboard_picker_border))
            }
        }
        options.forEachIndexed { index, option ->
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = android.view.Gravity.CENTER
                contentDescription = option.description
                isClickable = false
                isFocusable = false
                background = pickerOptionBackground(index == 0)
            }
            if (option.icon != null) {
                item.addView(ImageView(this).apply {
                    setImageResource(option.icon)
                    imageTintList = android.content.res.ColorStateList.valueOf(
                        keyboardColor(R.color.keyboard_icon_foreground),
                    )
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, LinearLayout.LayoutParams(dp(21), dp(21)))
                item.addView(TextView(this).apply {
                    text = option.label
                    textSize = 9f
                    gravity = android.view.Gravity.CENTER
                    setTextColor(keyboardColor(R.color.keyboard_foreground))
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                })
            } else {
                item.addView(TextView(this).apply {
                    text = option.label
                    textSize = 17f
                    gravity = android.view.Gravity.CENTER
                    setTextColor(keyboardColor(R.color.keyboard_foreground))
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                })
            }
            content.addView(item, LinearLayout.LayoutParams(dp(58), dp(48)).apply {
                if (index > 0) marginStart = dp(2)
            })
        }
        punctuationPickerIndex = if (options.first().icon != null) options.size / 2 else 0
        punctuationPickerContent = content
        val popupWidth = dp(options.size * 60 + 6)
        punctuationPicker = PopupWindow(content, popupWidth, dp(54), false).apply {
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
            isOutsideTouchable = false
            isTouchable = false
            elevation = dp(10).toFloat()
            showAsDropDown(anchor, anchor.width / 2 - popupWidth / 2, -anchor.height - dp(56))
        }
        content.post {
            content.getLocationOnScreen(IntArray(2).also { location ->
                punctuationPickerBounds.set(location[0], location[1], location[0] + content.width, location[1] + content.height)
            })
        }
    }

    private fun updateHorizontalOptionPicker(rawX: Float) {
        val content = punctuationPickerContent ?: return
        if (punctuationPickerBounds.width() <= 0) {
            val location = IntArray(2)
            content.getLocationOnScreen(location)
            punctuationPickerBounds.set(location[0], location[1], location[0] + content.width, location[1] + content.height)
        }
        val optionCount = content.childCount.coerceAtLeast(1)
        val relativeX = (rawX - punctuationPickerBounds.left).coerceIn(0f, punctuationPickerBounds.width().toFloat())
        punctuationPickerIndex = ((relativeX / punctuationPickerBounds.width().coerceAtLeast(1)) * optionCount)
            .toInt().coerceIn(0, optionCount - 1)
        for (index in 0 until optionCount) {
            content.getChildAt(index).background = pickerOptionBackground(index == punctuationPickerIndex)
        }
    }

    private fun pickerOptionBackground(selected: Boolean) =
        android.graphics.drawable.GradientDrawable().apply {
            setColor(
                if (selected) keyboardColor(R.color.keyboard_picker_selected)
                else android.graphics.Color.TRANSPARENT,
            )
            cornerRadius = dp(6).toFloat()
        }

    private fun dismissHorizontalOptionPicker() {
        punctuationPicker?.dismiss()
        punctuationPicker = null
        punctuationPickerContent = null
        punctuationPickerBounds.setEmpty()
    }

    private fun openKeyboardSettings() {
        runCatching {
            startActivity(
                Intent(this, KeyboardSettingsActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }.onFailure {
            Toast.makeText(this, "Keyboard settings could not be opened.", Toast.LENGTH_SHORT).show()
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
                updateShiftFromCursor()
                suggestionsDismissed = false
                refreshInputState()
                requestSuggestions()
            }
        }
    }

    private fun requestSuggestions() {
        if (sensitiveEditor || currentInputConnection == null) {
            suggestionController?.cancel()
            clearSuggestionViews()
            if (sensitiveEditor) suggestionStrip?.visibility = View.INVISIBLE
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
        val localeTag = subtypeLocale ?: editorLocale ?: java.util.Locale.getDefault().toLanguageTag()
        clearSuggestionViews()
        if (suggestionsDismissed) {
            suggestionController?.cancel()
            clearSuggestionViews()
            return
        }

        suggestionController().request(
            composing = composing.toString(),
            previousWord = lastCommittedWord,
            localeTag = localeTag,
            sensitiveEditor = false,
        ) { suggestions -> renderSuggestions(suggestions) }
    }

    private fun suggestionController(): LocalSuggestionController =
        suggestionController ?: LocalSuggestionController(
            engine = LocalSuggestionEngine(),
            learningStore = keyboardLearningStore,
            callbackExecutor = ContextCompat.getMainExecutor(this),
        ).also { suggestionController = it }

    private fun renderSuggestions(suggestions: List<KeyboardSuggestion>) {
        val strip = suggestionStrip ?: return
        if (!isInputViewShown()) {
            clearSuggestionViews()
            return
        }
        strip.removeAllViews()
        if (sensitiveEditor || suggestions.isEmpty() || suggestionsDismissed) {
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
            strip.addView(button, LinearLayout.LayoutParams(0, dp(34), 1f).apply {
                setMargins(dp(1), 0, dp(1), 0)
            })
        }
        strip.addView(Button(this).apply {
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
                suggestionsDismissed = true
                suggestionController?.cancel()
                clearSuggestionViews()
            }
        }, LinearLayout.LayoutParams(dp(28), dp(34)))
    }

    private fun clearSuggestionViews() {
        suggestionStrip?.apply {
            for (index in 0 until childCount) {
                getChildAt(index).apply {
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                    visibility = View.GONE
                }
            }
            removeAllViews()
            sendAccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
            visibility = View.VISIBLE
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
        "Space" -> ""
        "Delete" -> ""
        "Select", "Enter", "Language" -> ""
        "Context" -> ""
        "Shift" -> ""
        else -> if (shifted && label.length == 1) label.uppercase() else label
    }

    private fun refreshInputState() {
        shiftKeyIcon?.setImageResource(
            when {
                shiftLocked -> R.drawable.ic_shift_locked
                shifted -> R.drawable.ic_shift_up
                else -> R.drawable.ic_shift
            },
        )
        shiftKeyIcon?.contentDescription = when {
            shiftLocked -> "Shift lock enabled"
            shifted -> "Shift enabled"
            else -> "Shift disabled"
        }
        privacyStatus?.apply {
            setImageResource(if (sensitiveEditor) R.drawable.ic_privacy_sensitive else R.drawable.ic_privacy_normal)
            imageTintList = android.content.res.ColorStateList.valueOf(
                keyboardColor(R.color.keyboard_icon_foreground),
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
        actionKey?.apply {
            // The editor action is represented by the return-arrow vector.
            text = ""
            contentDescription = "Editor action ${actionLabel()}"
        }
        rootView?.let { view ->
            // The key labels are refreshed without examining the text in the editor.
            for (containerIndex in 0 until view.childCount) {
                val container = view.getChildAt(containerIndex) as? LinearLayout ?: continue
                for (rowIndex in 0 until container.childCount) {
                    val row = container.getChildAt(rowIndex) as? LinearLayout ?: continue
                    for (keyIndex in 0 until row.childCount) {
                        val keyView = row.getChildAt(keyIndex)
                        val button = (keyView as? Button)
                            ?: (keyView as? FrameLayout)?.getChildAt(0) as? Button
                            ?: continue
                        val tag = button.tag as? String ?: continue
                        button.text = displayLabel(tag)
                    }
                }
            }
        }
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

}

internal object EditorCapitalization {
    private const val CAPITALIZATION_FLAGS =
        InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or
            InputType.TYPE_TEXT_FLAG_CAP_WORDS or
            InputType.TYPE_TEXT_FLAG_CAP_SENTENCES

    fun flags(inputType: Int): Int = inputType and CAPITALIZATION_FLAGS

    fun shouldShift(capitalizationFlags: Int, cursorCapsMode: Int): Boolean =
        capitalizationFlags != 0 && cursorCapsMode != 0
}

internal object EditorSelection {
    fun hasSelection(selectionStart: Int, selectionEnd: Int): Boolean =
        selectionStart >= 0 && selectionEnd >= 0 && selectionStart != selectionEnd
}

/** Returns the word around the cursor as offsets relative to the cursor position. */
internal object EditorWordSelection {
    fun range(before: String, after: String): Pair<Int, Int>? {
        val text = before + after
        val cursor = before.length
        if (text.isEmpty()) return null

        fun isWordCharacter(character: Char): Boolean =
            character.isLetterOrDigit() || character == '_' || character == '\'' || character == '’'

        var start = cursor
        var end = cursor
        if (start > 0 && isWordCharacter(text[start - 1])) {
            while (start > 0 && isWordCharacter(text[start - 1])) start--
            end = cursor
            while (end < text.length && isWordCharacter(text[end])) end++
        } else if (cursor < text.length && isWordCharacter(text[cursor])) {
            while (start < text.length && !isWordCharacter(text[start])) start++
            end = start
            while (end < text.length && isWordCharacter(text[end])) end++
        } else {
            return null
        }
        return (start - cursor) to (end - cursor)
    }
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
