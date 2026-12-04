package app.fluid.core

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/**
 * Minimal status activity for the Core application host. The platform's real surface is the
 * Binder service; this activity only confirms installation and service registration state.
 */
class CoreStatusActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(28), dp(20), dp(28))
        }
        content.addView(TextView(this).apply {
            text = "Fluid Core"
            textSize = 28f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        })
        content.addView(TextView(this).apply {
            text = "Shared services and permissions"
            textSize = 16f
            setPadding(0, dp(4), 0, dp(18))
        })
        content.addView(TextView(this).apply {
            text = """
                Fluid Core is installed.

                Package: $packageName
                Service: app.fluid.core.service.FluidCoreService
                Contract version: ${ContractVersion.CURRENT}

                First-party providers are registered automatically when the
                service starts. Applications bind through
                app.fluid.core.action.BIND_CORE.
            """.trimIndent()
            textSize = 14f
            setPadding(0, 0, 0, dp(18))
        })
        content.addView(TextView(this).apply {
            text = "Applications"
            textSize = 20f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(0, dp(16), 0, dp(8))
        })
        content.addView(Button(this).apply {
            text = "Fluid Keyboard settings"
            contentDescription = "Open Fluid Keyboard settings"
            gravity = Gravity.CENTER
            setOnClickListener { openKeyboardSettings() }
        })
        content.addView(TextView(this).apply {
            text = "Keyboard settings open in Fluid Keyboard. Its preferences, dictionary and clipboard data remain owned by that app."
            textSize = 13f
            setPadding(0, dp(4), 0, 0)
        })

        setContentView(ScrollView(this).apply {
            isFillViewport = true
            addView(content)
        })
    }

    private fun openKeyboardSettings() {
        val intent = Intent("app.fluid.keyboard.action.OPEN_SETTINGS")
            .setClassName("app.fluid.keyboard", "app.fluid.keyboard.KeyboardSettingsBridgeActivity")
            .setPackage("app.fluid.keyboard")
        runCatching { startActivity(intent) }
            .onFailure {
                Toast.makeText(
                    this,
                    "Fluid Keyboard is not installed or cannot be opened.",
                    Toast.LENGTH_SHORT,
                ).show()
            }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
