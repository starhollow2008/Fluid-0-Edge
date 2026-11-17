package app.fluid.core.service

import android.Manifest
import app.fluid.core.FluidScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AndroidPermissionForScopeTest {
    @Test
    fun `contacts microphone and SMS scopes map to platform permissions`() {
        assertEquals(
            Manifest.permission.READ_CONTACTS,
            AndroidPermissionForScope.resolve(FluidScope(FluidScope.CONTACTS_READ)),
        )
        assertEquals(
            Manifest.permission.RECORD_AUDIO,
            AndroidPermissionForScope.resolve(FluidScope(FluidScope.MICROPHONE_CAPTURE)),
        )
        assertEquals(
            Manifest.permission.SEND_SMS,
            AndroidPermissionForScope.resolve(FluidScope(FluidScope.MESSAGES_SEND)),
        )
    }

    @Test
    fun `URI and consent based scopes do not use broad package permissions`() {
        assertNull(AndroidPermissionForScope.resolve(FluidScope(FluidScope.MEDIA_READ)))
        assertNull(AndroidPermissionForScope.resolve(FluidScope(FluidScope.FILES_WRITE)))
        assertNull(AndroidPermissionForScope.resolve(FluidScope(FluidScope.SCREEN_CONTEXT_READ)))
        assertNull(AndroidPermissionForScope.resolve(FluidScope("sample.echo")))
    }
}
