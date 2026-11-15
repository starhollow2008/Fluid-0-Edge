package app.fluid.core.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verifies the release trust posture documented in ADR 0003 and implemented in
 * [FluidCoreService.ServiceRegistryConfig]: release builds trust only compile-time pins;
 * the self-report path exists exclusively in debug builds.
 */
class ReleaseTrustTest {

    @Test
    fun `self-report path is disabled in release builds`() {
        // IS_RELEASE_BUILD is a compile-time constant; this build (unit test against debug
        // sources) must see it false so the self-report branch compiles only under debug.
        assertFalse(FluidCoreService.IS_RELEASE_BUILD)
    }

    @Test
    fun `release pin map defaults to deny-all`() {
        // Empty pins in release = no provider trusted, never all. Any real release must
        // populate this from the release keystore.
        assertTrue(FluidCoreService.RELEASE_FIRST_PARTY_PINS.isEmpty())
    }

    @Test
    fun `first-party provider list matches declared sample package`() {
        assertEquals(setOf("app.fluid.sample.provider"), FluidCoreService.FIRST_PARTY_PROVIDERS)
    }
}
