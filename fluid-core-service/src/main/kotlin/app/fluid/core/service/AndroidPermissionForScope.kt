package app.fluid.core.service

import android.Manifest
import app.fluid.core.FluidScope

/**
 * Maps scopes with a direct Android runtime permission to the platform permission that must
 * be re-checked by PackageManager at invocation time.
 *
 * Media/files/screen capture are intentionally absent: they use scoped URI grants, SAF grants,
 * or MediaProjection consent tokens, not a package-wide runtime permission.
 */
internal object AndroidPermissionForScope {
    fun resolve(scope: FluidScope): String? = when (scope.value) {
        FluidScope.CONTACTS_READ -> Manifest.permission.READ_CONTACTS
        FluidScope.MESSAGES_SEND -> Manifest.permission.SEND_SMS
        FluidScope.MICROPHONE_CAPTURE -> Manifest.permission.RECORD_AUDIO
        else -> null
    }
}
