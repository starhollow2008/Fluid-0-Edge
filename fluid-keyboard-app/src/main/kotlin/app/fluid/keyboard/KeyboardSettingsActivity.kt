package app.fluid.keyboard

import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import android.view.inputmethod.InputMethodManager
import androidx.activity.ComponentActivity
import androidx.core.content.getSystemService

/** Keyboard-owned settings home. Core can open this screen but never reads its preferences. */
class KeyboardSettingsActivity : ComponentActivity() {
    private lateinit var launcherEntrySwitch: Switch

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(28))
        }
        content.addView(TextView(this).apply {
            text = "Keyboard settings"
            textSize = 26f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            contentDescription = "Keyboard settings"
        })
        content.addView(TextView(this).apply {
            text = "Configure Fluid Keyboard. Keyboard preferences and personal data remain stored by Fluid Keyboard."
            textSize = 14f
            setPadding(0, dp(8), 0, dp(18))
        })

        addSection(content, "Setup and typing")
        addAction(content, "Open Android keyboard settings", "Open Android keyboard settings") {
            openAndroidKeyboardSettings()
        }
        addAction(content, "Show keyboard picker", "Show keyboard picker") {
            getSystemService<InputMethodManager>()?.showInputMethodPicker()
        }
        addAction(content, "Try keyboard", "Try Fluid Keyboard") {
            if (isLauncherEntryVisible()) {
                startActivity(Intent(this, KeyboardActivity::class.java))
            } else {
                Toast.makeText(
                    this,
                    "Restore the app-list entry to open the local typing test.",
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }

        addSection(content, "Language and layout")
        addAction(content, "Manage enabled languages and keyboards", "Manage enabled languages and keyboards") {
            openAndroidKeyboardSettings()
        }
        content.addView(TextView(this).apply {
            text = "Fluid Keyboard currently provides English (US) and Spanish input methods. Android manages which input methods and languages are enabled."
            textSize = 13f
            setPadding(0, dp(2), 0, dp(8))
        })

        addSection(content, "Appearance")
        content.addView(TextView(this).apply {
            text = "Appearance customization is not available yet. The keyboard currently uses its built-in key palette."
            textSize = 13f
            setPadding(0, dp(2), 0, dp(8))
        })

        addSection(content, "Dictionary and personalization")
        addAction(content, "Manage Android personal dictionary", "Manage Android personal dictionary") {
            runCatching { startActivity(Intent("android.settings.USER_DICTIONARY_SETTINGS")) }
                .onFailure {
                    Toast.makeText(this, "Android personal dictionary settings are unavailable.", Toast.LENGTH_SHORT).show()
                }
        }
        addAction(content, "Personalization and privacy", "Open personalization and privacy settings") {
            startActivity(Intent(this, KeyboardPrivacySettingsActivity::class.java))
        }

        addSection(content, "Clipboard")
        addAction(content, "Clipboard history settings", "Open clipboard history settings") {
            startActivity(Intent(this, KeyboardPrivacySettingsActivity::class.java))
        }
        addAction(content, "Manage pinned snippets", "Manage pinned snippets") {
            startActivity(Intent(this, PinnedSnippetsActivity::class.java))
        }

        addSection(content, "App visibility")
        content.addView(TextView(this).apply {
            text = "Keep Fluid Keyboard in the app list, or hide its launcher entry. Hiding it does not disable the keyboard or remove it from Android's input-method list. You can reopen these settings from Fluid Core."
            textSize = 13f
            setPadding(0, dp(2), 0, dp(8))
        })
        launcherEntrySwitch = Switch(this).apply {
            text = "Show Fluid Keyboard in the app list"
            contentDescription = "Show Fluid Keyboard launcher entry"
            gravity = Gravity.CENTER_VERTICAL
            isChecked = isLauncherEntryVisible()
            setOnCheckedChangeListener { _, visible -> setLauncherEntryVisible(visible) }
        }
        content.addView(launcherEntrySwitch)

        setContentView(ScrollView(this).apply {
            isFillViewport = true
            addView(content)
        })
    }

    override fun onResume() {
        super.onResume()
        if (::launcherEntrySwitch.isInitialized) {
            launcherEntrySwitch.isChecked = isLauncherEntryVisible()
        }
    }

    private fun addSection(parent: LinearLayout, title: String) {
        parent.addView(TextView(this).apply {
            text = title
            textSize = 19f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(0, dp(20), 0, dp(8))
        })
    }

    private fun addAction(
        parent: LinearLayout,
        title: String,
        description: String,
        action: () -> Unit,
    ) {
        parent.addView(Button(this).apply {
            text = title
            contentDescription = description
            setOnClickListener { action() }
        })
    }

    private fun openAndroidKeyboardSettings() {
        runCatching { startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)) }
            .onFailure {
                Toast.makeText(this, "Android keyboard settings could not be opened.", Toast.LENGTH_SHORT).show()
            }
    }

    private fun isLauncherEntryVisible(): Boolean =
        packageManager.getComponentEnabledSetting(launcherComponent) !=
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED

    private fun setLauncherEntryVisible(visible: Boolean) {
        runCatching {
            packageManager.setComponentEnabledSetting(
                launcherComponent,
                if (visible) PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
                else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.DONT_KILL_APP,
            )
        }.onFailure {
            launcherEntrySwitch.isChecked = isLauncherEntryVisible()
            Toast.makeText(this, "The launcher entry could not be updated.", Toast.LENGTH_SHORT).show()
        }
    }

    private val launcherComponent: ComponentName
        get() = ComponentName(this, "${packageName}.KeyboardLauncher")

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()
}
