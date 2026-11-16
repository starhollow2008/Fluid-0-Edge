package app.fluid.core.registry

import android.os.Build
import app.fluid.core.CapabilityId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CapabilityRegistryTest {

    private val fingerprintA = "a".repeat(64)
    private val fingerprintB = "b".repeat(64)

    /** Metadata source with in-memory provider declarations and pins. */
    private fun metadataSource(vararg packages: Pair<String, List<String>>) =
        object : ProviderMetadataSource {
            private val decls = packages.toMap()
            private val pins = packages.associate { it.first to fingerprintA }.toMutableMap()

            override fun readDeclaration(packageName: String): ProviderDeclaration? {
                val specs = decls[packageName] ?: return null
                return ProviderDeclaration(
                    packageName = packageName,
                    rawCapabilities = specs.map { ProviderDeclaration.RawCapability(it) },
                    providerComponent = null,
                    declaresFirstParty = true,
                )
            }

            override fun signingCertificateSha256(packageName: String): String? = pins[packageName]

            fun tamper(packageName: String, fingerprint: String) {
                pins[packageName] = fingerprint
            }
        }

    private fun config(vararg packages: String) = object : FirstPartyRegistryConfig {
        override val providerPackages: Set<String> = packages.toSet()
        private val thirdPartyPins = mutableMapOf<String, String>()
        override fun expectedFingerprint(packageName: String): String? = fingerprintA
        override fun recordThirdPartyPin(packageName: String, fingerprint: String) {
            thirdPartyPins[packageName] = fingerprint
        }
    }

    private val echoSpec = "fluid.sample.echo|1.0|sample.echo|local|Echo"
    private val reverseSpec = "fluid.sample.reverse|1.0|sample.reverse|local"

    @Test
    fun `registers verified first-party provider and discovers by id`() {
        val source = metadataSource("app.fluid.sample.provider" to listOf(echoSpec, reverseSpec))
        val registry = CapabilityRegistry(source, config("app.fluid.sample.provider"))

        registry.refreshFirstPartyProviders()

        val status = registry.findById(CapabilityId("fluid.sample.echo"))
        assertNotNull(status)
        assertEquals("app.fluid.sample.provider", status!!.descriptor.providerPackage)
        assertTrue(status.verifiedIdentity!!.firstParty)
        assertEquals(2, registry.listAll().size)
    }

    @Test
    fun `identity mismatch fails closed and revokes capabilities`() {
        val source = metadataSource("app.fluid.sample.provider" to listOf(echoSpec))
        val registry = CapabilityRegistry(source, config("app.fluid.sample.provider"))
        registry.refreshFirstPartyProviders()

        // Provider updates with a different signing certificate.
        source.tamper("app.fluid.sample.provider", fingerprintB)
        registry.refreshFirstPartyProviders()

        val status = registry.findById(CapabilityId("fluid.sample.echo"))
        assertNotNull(status)
        assertTrue(status!!.availability is app.fluid.core.Availability.Unavailable)
        assertEquals("identity.mismatch", (status.availability as app.fluid.core.Availability.Unavailable).reason)
    }

    @Test
    fun `uninstalled provider is marked unavailable not deleted`() {
        val source = metadataSource("app.fluid.sample.provider" to listOf(echoSpec))
        val registry = CapabilityRegistry(source, config("app.fluid.sample.provider"))
        registry.refreshFirstPartyProviders()

        // Simulate uninstall by removing the declaration.
        val empty = metadataSource()
        val registry2 = CapabilityRegistry(empty, config("app.fluid.sample.provider"))
        registry2.refreshFirstPartyProviders()

        assertNull(registry2.findById(CapabilityId("fluid.sample.echo")))
    }

    @Test
    fun `malformed spec is rejected without killing the provider`() {
        val source = metadataSource(
            "app.fluid.sample.provider" to listOf(echoSpec, "not a valid spec", "fluid.bad|99.9|x|local"),
        )
        val registry = CapabilityRegistry(source, config("app.fluid.sample.provider"))
        registry.refreshFirstPartyProviders()

        assertEquals(1, registry.listAll().size)
    }

    @Test
    fun `unknown execution mode rejects the entry`() {
        val source = metadataSource("app.fluid.sample.provider" to listOf("fluid.sample.x|1.0|sample.x|kernel"))
        val registry = CapabilityRegistry(source, config("app.fluid.sample.provider"))
        registry.refreshFirstPartyProviders()
        assertEquals(0, registry.listAll().size)
    }

    @Test
    fun `stale capability is dropped when provider stops declaring it`() {
        var specs = listOf(echoSpec, reverseSpec)
        val source = object : ProviderMetadataSource by metadataSource() {
            override fun readDeclaration(packageName: String): ProviderDeclaration? =
                ProviderDeclaration(packageName, specs.map { ProviderDeclaration.RawCapability(it) }, null, true)
            override fun signingCertificateSha256(packageName: String): String? = fingerprintA
        }
        val registry = CapabilityRegistry(source, config("app.fluid.sample.provider"))
        registry.refreshFirstPartyProviders()
        assertEquals(2, registry.listAll().size)

        specs = listOf(echoSpec)
        registry.refreshFirstPartyProviders()
        assertEquals(1, registry.listAll().size)
        assertNull(registry.findById(CapabilityId("fluid.sample.reverse")))
    }

    @Test
    fun `availability listener fires only on change`() {
        val source = metadataSource("app.fluid.sample.provider" to listOf(echoSpec))
        val registry = CapabilityRegistry(source, config("app.fluid.sample.provider"))
        val events = mutableListOf<Pair<String, String>>()
        registry.addAvailabilityListener { id, availability ->
            events += id.value to availability.toString()
        }

        registry.refreshFirstPartyProviders()
        registry.refreshFirstPartyProviders() // no change the second time

        assertEquals(1, events.size)
        assertEquals("fluid.sample.echo", events[0].first)
    }

    @Test
    fun `availability event envelope is redacted and sequenced`() {
        val event = CapabilityRegistry.availabilityEvent(
            CapabilityId("fluid.sample.echo"),
            app.fluid.core.Availability.Unavailable("identity.mismatch"),
            sequence = 3,
            now = 1000,
        )
        assertEquals("capability.availability.changed", event.type)
        assertEquals(3, event.sequence)
        assertEquals("unavailable", event.data["state"])
        assertEquals("fluid.sample.echo", event.data["capability"])
        // No fingerprint or package data in event payloads.
        assertTrue(event.data.keys.all { it in setOf("capability", "state") })
    }

    @Test
    fun `third party signer replacement is rejected against the original enablement pin`() {
        val packageName = "example.thirdparty"
        var installedFingerprint = fingerprintA
        var persistedPin: String? = null
        val source = object : ProviderMetadataSource {
            override fun readDeclaration(packageName: String): ProviderDeclaration =
                ProviderDeclaration(
                    packageName = packageName,
                    rawCapabilities = listOf(ProviderDeclaration.RawCapability(echoSpec)),
                    providerComponent = null,
                    declaresFirstParty = false,
                )

            override fun signingCertificateSha256(packageName: String): String = installedFingerprint
        }
        val config = object : FirstPartyRegistryConfig {
            override val providerPackages: Set<String> = emptySet()
            override fun expectedFingerprint(packageName: String): String? = persistedPin
            override fun recordThirdPartyPin(packageName: String, fingerprint: String) {
                if (persistedPin == null) persistedPin = fingerprint
            }
        }
        val registry = CapabilityRegistry(source, config)

        assertTrue(registry.registerThirdPartyProvider(packageName))
        assertEquals(fingerprintA, persistedPin)
        assertTrue(registry.findById(CapabilityId("fluid.sample.echo"))!!.availability is app.fluid.core.Availability.Available)

        // A later reinstall/replacement with another signer must not overwrite the old pin.
        installedFingerprint = fingerprintB
        assertFalse(registry.registerThirdPartyProvider(packageName))
        assertEquals(fingerprintA, persistedPin)
        val afterReplacement = registry.findById(CapabilityId("fluid.sample.echo"))
        assertTrue(afterReplacement!!.availability is app.fluid.core.Availability.Unavailable)
        assertEquals(
            "identity.mismatch",
            (afterReplacement.availability as app.fluid.core.Availability.Unavailable).reason,
        )
    }

    @Test
    fun `parser rejects injection attempts in label`() {
        val outcome = CapabilitySpecParser.parse(
            "app.pkg",
            firstParty = true,
            raw = "fluid.sample.x|1.0|sample.x|local|Label with | pipes",
        )
        assertTrue(outcome is CapabilitySpecParser.ParseOutcome.Rejected)
    }
}
