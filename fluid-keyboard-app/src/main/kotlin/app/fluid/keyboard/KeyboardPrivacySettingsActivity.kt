package app.fluid.keyboard

import android.app.AlertDialog
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity

/** User-visible controls for optional, local, word-only keyboard personalization. */
class KeyboardPrivacySettingsActivity : ComponentActivity() {
    private val store: KeyboardLearningStore by lazy {
        SharedPreferencesKeyboardLearningStore(applicationContext)
    }
    private val clipboardHistoryStore: ClipboardHistoryStore by lazy {
        SharedPreferencesClipboardHistoryStore(applicationContext)
    }
    private val emojiRecentsStore: EmojiRecentsStore by lazy {
        SharedPreferencesEmojiRecentsStore(applicationContext)
    }

    private lateinit var learningSwitch: Switch
    private lateinit var clipboardHistorySwitch: Switch
    private lateinit var emojiRecentsSwitch: Switch
    private lateinit var wordsSummary: TextView
    private lateinit var wordsContainer: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(24))
        }
        content.addView(
            TextView(this).apply {
                text = "Personalization & privacy"
                textSize = 25f
                setPadding(0, 0, 0, dp(8))
            },
        )
        content.addView(
            TextView(this).apply {
                text = "Personalization is off by default. When enabled, Fluid learns only words confirmed by Android's active spell-checker dictionary. Add names, slang and specialist terms to Android's personal dictionary if they should be retained. Fluid never stores full messages or surrounding text; password and sensitive fields are always excluded."
                textSize = 14f
                setPadding(0, 0, 0, dp(16))
            },
        )

        learningSwitch = Switch(this).apply {
            text = "Learn individual words"
            contentDescription = "Enable personal word learning"
            isChecked = store.isEnabled()
            setOnCheckedChangeListener { _, enabled ->
                // CompoundButton owns checked-state transitions. Persist the state
                // supplied by the widget instead of sampling isChecked during click dispatch.
                store.setEnabled(enabled)
                renderWords()
            }
            setOnClickListener {
                val enabled = store.isEnabled()
                Toast.makeText(
                    this@KeyboardPrivacySettingsActivity,
                    if (enabled) "Personal word learning enabled." else "Personal word learning paused.",
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
        content.addView(learningSwitch)

        content.addView(
            TextView(this).apply {
                text = "Clipboard history"
                textSize = 19f
                setPadding(0, dp(24), 0, dp(6))
            },
        )
        content.addView(
            TextView(this).apply {
                text = "Off by default. When enabled, Fluid saves up to 20 copied text items locally while the Fluid keyboard is open. It does not collect in other apps or in password/sensitive fields. Turning this off clears the saved history."
                textSize = 14f
                setPadding(0, 0, 0, dp(10))
            },
        )
        clipboardHistorySwitch = Switch(this).apply {
            text = "Save clipboard history"
            contentDescription = "Enable clipboard history"
            isChecked = clipboardHistoryStore.isEnabled()
            setOnClickListener {
                val enabled = isChecked
                clipboardHistoryStore.setEnabled(enabled)
                Toast.makeText(
                    this@KeyboardPrivacySettingsActivity,
                    if (enabled) "Clipboard history enabled." else "Clipboard history disabled and cleared.",
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
        content.addView(clipboardHistorySwitch)

        content.addView(
            TextView(this).apply {
                text = "Emoji recents"
                textSize = 19f
                setPadding(0, dp(24), 0, dp(6))
            },
        )
        content.addView(
            TextView(this).apply {
                text = "Off by default. When enabled, Fluid keeps up to 30 recently used emoji locally. Turning this off clears the saved recents."
                textSize = 14f
                setPadding(0, 0, 0, dp(10))
            },
        )
        emojiRecentsSwitch = Switch(this).apply {
            text = "Save recently used emoji"
            contentDescription = "Enable emoji recents"
            isChecked = emojiRecentsStore.isEnabled()
            setOnClickListener {
                val enabled = isChecked
                emojiRecentsStore.setEnabled(enabled)
                Toast.makeText(
                    this@KeyboardPrivacySettingsActivity,
                    if (enabled) "Emoji recents enabled." else "Emoji recents disabled and cleared.",
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
        content.addView(emojiRecentsSwitch)

        content.addView(
            Button(this).apply {
                text = "Clear clipboard history"
                contentDescription = "Clear clipboard history"
                setOnClickListener {
                    AlertDialog.Builder(this@KeyboardPrivacySettingsActivity)
                        .setTitle("Clear clipboard history?")
                        .setMessage("This permanently removes the locally saved clipboard items.")
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton("Clear") { _, _ ->
                            clipboardHistoryStore.clear()
                            Toast.makeText(this@KeyboardPrivacySettingsActivity, "Clipboard history cleared.", Toast.LENGTH_SHORT).show()
                        }
                        .show()
                }
            },
        )

        wordsSummary = TextView(this).apply {
            textSize = 17f
            setPadding(0, dp(20), 0, dp(8))
            text = "Learned words"
        }
        content.addView(wordsSummary)

        wordsContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        content.addView(wordsContainer)

        content.addView(
            Button(this).apply {
                text = "Clear all learned words"
                contentDescription = "Clear all learned words"
                setOnClickListener { confirmClear() }
            },
        )

        setContentView(ScrollView(this).apply { addView(content) })
        renderWords()
    }

    override fun onResume() {
        super.onResume()
        if (::learningSwitch.isInitialized) {
            // Refresh state after returning from a child screen without replacing the
            // explicit click listener that writes user changes.
            learningSwitch.isChecked = store.isEnabled()
            clipboardHistorySwitch.isChecked = clipboardHistoryStore.isEnabled()
            emojiRecentsSwitch.isChecked = emojiRecentsStore.isEnabled()
            renderWords()
        }
    }

    private fun renderWords() {
        val words = store.list()
        wordsSummary.text = "Learned words (" + words.size + ")"
        wordsContainer.removeAllViews()
        if (words.isEmpty()) {
            wordsContainer.addView(
                TextView(this).apply {
                    text = "No learned words."
                    textSize = 14f
                    setPadding(0, 0, 0, dp(10))
                },
            )
            return
        }
        words.forEach { learned ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(4), 0, dp(4))
            }
            row.addView(
                TextView(this).apply {
                    text = learned.word + "  ·  " + learned.frequency
                    contentDescription = "Learned word " + learned.word
                    textSize = 15f
                },
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
            )
            row.addView(
                Button(this).apply {
                    text = "Remove"
                    contentDescription = "Remove learned word " + learned.word
                    setOnClickListener {
                        store.remove(learned.word)
                        renderWords()
                    }
                },
            )
            wordsContainer.addView(row)
        }
    }

    private fun confirmClear() {
        val dialog = AlertDialog.Builder(this)
            .setTitle("Clear learned words?")
            .setMessage("This permanently removes the local word list.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Clear") { _, _ ->
                store.clear()
                renderWords()
            }
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).contentDescription =
                "Confirm clear learned words"
        }
        dialog.show()
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()
}
