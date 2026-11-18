package app.fluid.keyboard

import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.core.content.getSystemService

/**
 * User-facing setup surface and a local editor to exercise the system IME.
 * The activity never stores, logs or exports typed content.
 */
class KeyboardActivity : ComponentActivity() {
    internal lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(24), dp(20), dp(28))
        }
        val scroll = ScrollView(this).apply {
            addView(content)
        }

        content.addView(
            TextView(this).apply {
                text = "Fluid Keyboard"
                textSize = 26f
                typeface = Typeface.DEFAULT_BOLD
            },
        )
        content.addView(
            TextView(this).apply {
                text = "A native Android keyboard. Normal typing stays independent of Fluid Core and AI."
                textSize = 15f
                setPadding(0, dp(8), 0, dp(14))
            },
        )

        status = TextView(this).apply {
            text = "The test fields are local. Fluid Keyboard does not save or log what you type."
            textSize = 13f
            setPadding(0, dp(8), 0, dp(8))
            contentDescription = "Keyboard editor action status"
        }
        content.addView(status)

        content.addView(
            Button(this).apply {
                text = "Open Android keyboard settings"
                setOnClickListener {
                    runCatching {
                        startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
                    }.onFailure {
                        status.text = "Android keyboard settings could not be opened."
                    }
                }
            },
        )
        content.addView(
            Button(this).apply {
                text = "Show keyboard picker"
                setOnClickListener {
                    getSystemService<InputMethodManager>()?.showInputMethodPicker()
                }
            },
        )

        content.addView(
            Button(this).apply {
                text = "Personalization & privacy"
                contentDescription = "Open keyboard privacy settings"
                setOnClickListener {
                    startActivity(Intent(this@KeyboardActivity, KeyboardPrivacySettingsActivity::class.java))
                }
            },
        )

        content.addView(
            Button(this).apply {
                text = "Manage pinned snippets"
                contentDescription = "Manage pinned keyboard snippets"
                setOnClickListener {
                    startActivity(Intent(this@KeyboardActivity, PinnedSnippetsActivity::class.java))
                }
            },
        )

        content.addView(
            TextView(this).apply {
                text = "Try keyboard"
                textSize = 18f
                typeface = Typeface.DEFAULT_BOLD
                setPadding(0, dp(18), 0, dp(6))
            },
        )

        val textEditor = EditText(this).apply {
            hint = "Type here to try Fluid Keyboard"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setSingleLine(true)
            // Set the action after single-line configuration because TextView may adjust
            // editor flags while changing its input mode.
            imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            contentDescription = "Standard text input test field"
            setOnEditorActionListener { _, actionId, event ->
                when {
                    actionId == EditorInfo.IME_ACTION_SEARCH -> {
                        status.text = "Search editor action received (id=$actionId)."
                        true
                    }
                    event?.keyCode == android.view.KeyEvent.KEYCODE_ENTER &&
                        event.action == android.view.KeyEvent.ACTION_DOWN -> {
                        status.text = "Enter fallback received (id=$actionId)."
                        true
                    }
                    else -> false
                }
            }
        }
        content.addView(
            textEditor,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(56),
            ),
        )

        content.addView(
            TextView(this).apply {
                text = "Sensitive field"
                textSize = 18f
                typeface = Typeface.DEFAULT_BOLD
                setPadding(0, dp(18), 0, dp(6))
            },
        )

        val passwordEditor = EditText(this).apply {
            hint = "Password input (learning disabled)"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            imeOptions = EditorInfo.IME_ACTION_DONE or
                EditorInfo.IME_FLAG_NO_EXTRACT_UI or
                EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            setSingleLine(true)
            contentDescription = "Sensitive password input test field"
        }
        content.addView(
            passwordEditor,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(56),
            ),
        )

        setContentView(scroll)
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()
}
