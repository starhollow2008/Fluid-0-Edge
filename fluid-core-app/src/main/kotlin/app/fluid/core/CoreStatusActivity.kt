package app.fluid.core

import android.app.Activity
import android.os.Bundle
import android.widget.TextView

/**
 * Minimal status activity for the Core application host. The platform's real surface is the
 * Binder service; this activity only confirms installation and service registration state.
 */
class CoreStatusActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val text = TextView(this).apply {
            setPadding(48, 96, 48, 48)
            text = """
                Fluid Core is installed.

                Package: $packageName
                Service: app.fluid.core.service.FluidCoreService
                Contract version: ${ContractVersion.CURRENT}

                First-party providers are registered automatically when the
                service starts. Applications bind through
                app.fluid.core.action.BIND_CORE.
            """.trimIndent()
            textSize = 16f
        }
        setContentView(text)
    }
}
