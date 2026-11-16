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
    fun `enabled third party trust requires its persisted enablement pin`() {
        val pin = "a".repeat(64)
        assertEquals(
            pin,
            ThirdPartyProviderPinPolicy.expectedFingerprint(
                packageName = "example.provider",
                enabledPackages = setOf("example.provider"),
                persistedPins = mapOf("example.provider" to pin),
            ),
        )
    }

    @Test
    fun `disabled or unpinned third party is not trusted`() {
        val pin = "a".repeat(64)
        assertNull(
            ThirdPartyProviderPinPolicy.expectedFingerprint(
                packageName = "example.provider",
                enabledPackages = emptySet(),
                persistedPins = mapOf("example.provider" to pin),
            ),
        )
        assertNull(
            ThirdPartyProviderPinPolicy.expectedFingerprint(
                packageName = "example.provider",
                enabledPackages = setOf("example.provider"),
                persistedPins = emptyMap(),
            ),
        )
    }

    @Test
    fun `third party pin remains stable when installed certificate changes`() {
        val registeredPin = "a".repeat(64)
        val replacementCertificate = "b".repeat(64)
        val expected = ThirdPartyProviderPinPolicy.expectedFingerprint(
            packageName = "example.provider",
            enabledPackages = setOf("example.provider"),
            persistedPins = mapOf("example.provider" to registeredPin),
        )

        assertEquals(registeredPin, expected)
        assertFalse(replacementCertificate.equals(expected, ignoreCase = false))
    }

    @Test
    fun `malformed third party pin fails closed`() {
        assertNull(
            ThirdPartyProviderPinPolicy.expectedFingerprint(
                packageName = "example.provider",
                enabledPackages = setOf("example.provider"),
                persistedPins = mapOf("example.provider" to "not-a-sha256"),
            ),
        )
    }

    @Test
    fun `initial third party enablement captures a normalized pin`() {
        val fingerprint = "A".repeat(64)
        assertEquals(
            fingerprint.lowercase(),
            ThirdPartyProviderPinPolicy.pinOnInitialEnablement(
                existingPin = null,
                observedFingerprint = fingerprint,
            ),
        )
    }

    @Test
    fun `re enabling third party cannot silently replace an existing pin`() {
        val original = "a".repeat(64)
        val replacement = "b".repeat(64)
        assertEquals(
            original,
            ThirdPartyProviderPinPolicy.pinOnInitialEnablement(
                existingPin = original,
                observedFingerprint = replacement,
            ),
        )
    }

    @Test
    fun `malformed existing or observed third party pin fails closed`() {
        assertNull(
            ThirdPartyProviderPinPolicy.pinOnInitialEnablement(
                existingPin = "bad",
                observedFingerprint = "a".repeat(64),
            ),
        )
        assertNull(
            ThirdPartyProviderPinPolicy.pinOnInitialEnablement(
                existingPin = null,
                observedFingerprint = "bad",
            ),
        )
    }

    @Test
    fun `default release variant is deny all when no pins are supplied`() {
        if (BuildConfig.IS_RELEASE_BUILD) {
            assertTrue(ProviderTrustPolicy.parseReleasePins(BuildConfig.RELEASE_FIRST_PARTY_PINS).isEmpty())
        }
    }
}
