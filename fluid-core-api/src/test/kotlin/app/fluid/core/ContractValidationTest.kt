package app.fluid.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ContractValidationTest {

    @Test
    fun `capability id accepts namespaced lowercase ids`() {
        assertEquals(listOf("fluid", "sample", "echo"), CapabilityId("fluid.sample.echo").segments)
        CapabilityId("fluid.capture.qr.decode")
        CapabilityId("a.b.c_1")
    }

    @Test(expected = IllegalArgumentException::class)
    fun `capability id rejects single segment`() {
        CapabilityId("echo")
    }

    @Test(expected = IllegalArgumentException::class)
    fun `capability id rejects uppercase and spaces`() {
        CapabilityId("Fluid.Sample Echo")
    }

    @Test
    fun `contract version ordering is major then minor`() {
        assertTrue(ContractVersion(1, 0) < ContractVersion(1, 2))
        assertTrue(ContractVersion(1, 9) < ContractVersion(2, 0))
        assertEquals("1.0", ContractVersion(1, 0).toString())
        assertEquals(ContractVersion(1, 0), ContractVersion.parse("1.0"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `contract version rejects zero major`() {
        ContractVersion(0, 3)
    }

    @Test
    fun `fluid scope rejects malformed names`() {
        FluidScope(FluidScope.CONTACTS_READ)
        FluidScope("custom.data.kind")
    }

    @Test(expected = IllegalArgumentException::class)
    fun `fluid scope rejects uppercase`() {
        FluidScope("Contacts.Read")
    }

    @Test
    fun `provider identity enforces hex fingerprint`() {
        val fp = "a".repeat(64)
        ProviderIdentity("app.fluid.sample", fp, firstParty = true)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `provider identity rejects short fingerprint`() {
        ProviderIdentity("app.fluid.sample", "abc123", firstParty = true)
    }

    @Test
    fun `capability request enforces bounded arguments`() {
        CapabilityRequest(CapabilityId("fluid.sample.echo"), arguments = mapOf("text" to "hello"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `capability request rejects oversized argument value`() {
        CapabilityRequest(
            CapabilityId("fluid.sample.echo"),
            arguments = mapOf("text" to "x".repeat(PayloadLimits.MAX_STRING_VALUE_LENGTH + 1)),
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun `capability request rejects out-of-range deadline`() {
        CapabilityRequest(CapabilityId("fluid.sample.echo"), deadlineMillis = 0)
    }

    @Test
    fun `fluid error bounds message length`() {
        FluidError(ErrorCategory.PERMISSION_DENIED, "scope contacts.read denied", code = "scope.denied")
    }

    @Test(expected = IllegalArgumentException::class)
    fun `fluid error rejects oversized message`() {
        FluidError(ErrorCategory.BAD_REQUEST, "x".repeat(FluidError.MAX_MESSAGE_LENGTH + 1))
    }

    @Test
    fun `event envelope enforces bounded payload`() {
        EventEnvelope(
            type = EventEnvelope.CAPABILITY_AVAILABILITY_CHANGED,
            version = ContractVersion.CURRENT,
            sequence = 1,
            emittedAtElapsedMillis = 0,
            data = mapOf("capability" to "fluid.sample.echo", "state" to "available"),
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun `event envelope rejects oversized data map`() {
        EventEnvelope(
            type = "app.installed",
            version = ContractVersion.CURRENT,
            sequence = 1,
            emittedAtElapsedMillis = 0,
            data = (0 until PayloadLimits.MAX_MAP_ENTRIES + 1).associate { "k$it" to "v" },
        )
    }
}
