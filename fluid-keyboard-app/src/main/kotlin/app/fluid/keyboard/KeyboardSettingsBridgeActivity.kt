package app.fluid.keyboard

import android.app.Activity
import android.content.Intent
import android.os.Bundle

/** Signature-protected navigation bridge for Fluid Core; settings remain non-exported. */
class KeyboardSettingsBridgeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        startActivity(Intent(this, KeyboardSettingsActivity::class.java))
        finish()
    }
}
