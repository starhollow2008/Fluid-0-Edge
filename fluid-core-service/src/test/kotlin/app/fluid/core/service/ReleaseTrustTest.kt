package app.fluid.core.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReleaseTrustTest {
    @Test
    fun `generated build config identifies the active variant correctly`() {
        assertEquals(BuildConfig.BUILD_TYPE == "release", BuildConfig.IS_RELEASE_BUILD)
    }

    @Test
    fun `release mode never calls the installed certificate fallback`() {
        var fallbackCalled = false
        val policy = ProviderTrustPolicy(
            isReleaseBuild = true,
            releasePins = emptyMap(),
            debugFingerprintProvider = {
                fallbackCalled = true
                "f".repeat(64)
            },
        )

        assertNull(policy.expectedFingerprint("app.fluid.sample.provider"))
        assertFalse(fallbackCalled)
    }

    @Test
    fun `release mode accepts an explicit pin without consulting fallback`() {
        val expected = "a".repeat(64)
        var fallbackCalled = false
        val policy = ProviderTrustPolicy(
            isReleaseBuild = true,
            releasePins = mapOf("app.fluid.sample.provider" to expected),
            debugFingerprintProvider = {
                fallbackCalled = true
                "b".repeat(64)
            },
        )

        assertEquals(expected, policy.expectedFingerprint("app.fluid.sample.provider"))
        assertFalse(fallbackCalled)
    }

    @Test
    fun `debug mode may use installed certificate only when no pin exists`() {
        val expected = "c".repeat(64)
        var fallbackCalled = false
        val policy = ProviderTrustPolicy(
            isReleaseBuild = false,
            releasePins = emptyMap(),
            debugFingerprintProvider = {
                fallbackCalled = true
                expected
            },
        )

        assertEquals(expected, policy.expectedFingerprint("app.fluid.sample.provider"))
        assertTrue(fallbackCalled)
    }

    @Test
    fun `release pin parser validates and normalizes fingerprints`() {
        val fingerprint = "D".repeat(64)
        assertEquals(
            mapOf("app.fluid.sample.provider" to fingerprint.lowercase()),
            ProviderTrustPolicy.parseReleasePins("app.fluid.sample.provider=$fingerprint"),
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun `release pin parser rejects malformed fingerprints`() {
        ProviderTrustPolicy.parseReleasePins("app.fluid.sample.provider=not-a-sha256")
    }

    @Test(expected = IllegalArgumentException::class)
    fun `release pin parser rejects duplicate packages`() {
        val fingerprint = "a".repeat(64)
        ProviderTrustPolicy.parseReleasePins(
            "app.fluid.sample.provider=$fingerprint;app.fluid.sample.provider=$fingerprint",
        )
    }

    @Test
    fun `default release variant is deny all when no pins are supplied`() {
        if (BuildConfig.IS_RELEASE_BUILD) {
            assertTrue(ProviderTrustPolicy.parseReleasePins(BuildConfig.RELEASE_FIRST_PARTY_PINS).isEmpty())
        }
    }
}
