package app.fluid.core.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BinderCallerIdentityResolverTest {
    private val fingerprint = "a".repeat(64)

    @Test
    fun `resolves one external package and binds its signing fingerprint`() {
        val identity = BinderCallerIdentityResolver.resolve(
            uid = 10_123,
            processUid = 10_001,
            ownPackage = "app.fluid.core",
            packagesForUid = arrayOf("example.client"),
            signingCertificateSha256 = fingerprint,
        )

        assertEquals("example.client", identity?.packageName)
        assertEquals(fingerprint, identity?.signingCertificateSha256)
        assertEquals(10_123, identity?.uid)
        assertFalse(identity!!.isSelf)
    }

    @Test
    fun `recognizes Core itself only when UID and package both match`() {
        val identity = BinderCallerIdentityResolver.resolve(
            uid = 10_001,
            processUid = 10_001,
            ownPackage = "app.fluid.core",
            packagesForUid = arrayOf("app.fluid.core"),
            signingCertificateSha256 = fingerprint,
        )

        assertTrue(identity!!.isSelf)
        assertEquals("app.fluid.core", identity.packageName)
    }

    @Test
    fun `ambiguous shared UID package mapping is rejected`() {
        assertNull(
            BinderCallerIdentityResolver.resolve(
                uid = 10_001,
                processUid = 10_001,
                ownPackage = "app.fluid.core",
                packagesForUid = arrayOf("app.fluid.core", "other.shared.package"),
                signingCertificateSha256 = fingerprint,
            ),
        )
    }

    @Test
    fun `missing and malformed package mappings are rejected`() {
        assertNull(
            BinderCallerIdentityResolver.resolve(
                uid = 10_001,
                processUid = 10_001,
                ownPackage = "app.fluid.core",
                packagesForUid = null,
                signingCertificateSha256 = fingerprint,
            ),
        )
        assertNull(
            BinderCallerIdentityResolver.resolve(
                uid = 10_001,
                processUid = 10_001,
                ownPackage = "app.fluid.core",
                packagesForUid = arrayOf(""),
                signingCertificateSha256 = fingerprint,
            ),
        )
    }

    @Test
    fun `self UID mapped to a different package is rejected`() {
        assertNull(
            BinderCallerIdentityResolver.resolve(
                uid = 10_001,
                processUid = 10_001,
                ownPackage = "app.fluid.core",
                packagesForUid = arrayOf("other.shared.package"),
                signingCertificateSha256 = fingerprint,
            ),
        )
    }

    @Test
    fun `foreign UID cannot claim the Core package name`() {
        assertNull(
            BinderCallerIdentityResolver.resolve(
                uid = 10_123,
                processUid = 10_001,
                ownPackage = "app.fluid.core",
                packagesForUid = arrayOf("app.fluid.core"),
                signingCertificateSha256 = fingerprint,
            ),
        )
    }

    @Test
    fun `missing or malformed signing fingerprint is rejected`() {
        val packages = arrayOf("example.client")
        assertNull(
            BinderCallerIdentityResolver.resolve(
                uid = 10_123,
                processUid = 10_001,
                ownPackage = "app.fluid.core",
                packagesForUid = packages,
                signingCertificateSha256 = null,
            ),
        )
        assertNull(
            BinderCallerIdentityResolver.resolve(
                uid = 10_123,
                processUid = 10_001,
                ownPackage = "app.fluid.core",
                packagesForUid = packages,
                signingCertificateSha256 = "not-a-fingerprint",
            ),
        )
    }
}
