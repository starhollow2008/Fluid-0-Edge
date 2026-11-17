package app.fluid.core.wire

import app.fluid.core.Availability
import app.fluid.core.CapabilityDescriptor
import app.fluid.core.CapabilityId
import app.fluid.core.CapabilityRequest
import app.fluid.core.CapabilityResult
import app.fluid.core.CapabilityStatus
import app.fluid.core.ContractVersion
import app.fluid.core.ErrorCategory
import app.fluid.core.EventEnvelope
import app.fluid.core.ExecutionMode
import app.fluid.core.FluidError
import app.fluid.core.FluidScope
import app.fluid.core.ProviderHealth
import app.fluid.core.ProviderIdentity
import app.fluid.core.PayloadLimits
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WireCodecTest {

    private val descriptor = CapabilityDescriptor(
        id = CapabilityId("fluid.sample.echo"),
        providerPackage = "app.fluid.sample.provider",
        supportedContractVersions = listOf(ContractVersion(1, 1), ContractVersion(1, 0)),
        requiredScopes = listOf(FluidScope("sample.echo")),
        executionMode = ExecutionMode.LOCAL,
        label = "Echo",
    )

    @Test
    fun `request round trip preserves all fields`() {
        val request = CapabilityRequest(
            capabilityId = CapabilityId("fluid.sample.echo"),
            idempotencyKey = "k-1",
            deadlineMillis = 5_000,
            arguments = mapOf("text" to "hello"),
        )
        val decoded = WireCodec.decodeRequest(WireCodec.encodeRequest(request))
        assertEquals(request, decoded)
    }

    @Test
    fun `result round trip success`() {
        val result = CapabilityResult.Success(mapOf("echo" to "hi"))
        assertEquals(result, WireCodec.decodeResult(WireCodec.encodeResult(result)))
    }

    @Test
    fun `result round trip content uri`() {
        val result = CapabilityResult.ContentUri("content://app.fluid.sample/seq/1", "text/plain", 1024)
        assertEquals(result, WireCodec.decodeResult(WireCodec.encodeResult(result)))
    }

    @Test
    fun `result round trip failure with category`() {
        val result = CapabilityResult.Failure(FluidError(ErrorCategory.PERMISSION_DENIED, "denied", "scope.denied"))
        val decoded = WireCodec.decodeResult(WireCodec.encodeResult(result)) as CapabilityResult.Failure
        assertEquals(ErrorCategory.PERMISSION_DENIED, decoded.error.category)
        assertEquals("scope.denied", decoded.error.code)
    }

    @Test
    fun `unknown result kind fails typed`() {
        val raw = """{"wireVersion":1,"kind":"mystery"}"""
        try {
            WireCodec.decodeResult(raw)
            throw AssertionError("expected failure")
        } catch (e: WireCodec.WireCodecException) {
            assertTrue(e.message!!.contains("kind"))
        }
    }

    @Test
    fun `malformed json fails typed not with crash`() {
        try {
            WireCodec.decodeRequest("{not json")
            throw AssertionError("expected failure")
        } catch (_: WireCodec.WireCodecException) {
        }
    }

    @Test
    fun `newer wire schema is rejected fail-closed`() {
        val raw = """{"wireVersion":99,"capabilityId":"fluid.sample.echo","deadlineMillis":100}"""
        try {
            WireCodec.decodeRequest(raw)
            throw AssertionError("expected failure")
        } catch (e: WireCodec.WireCodecException) {
            assertTrue(e.message!!.contains("newer"))
        }
    }

    @Test
    fun `unknown fields from newer peer are ignored`() {
        val raw = """{"wireVersion":1,"capabilityId":"fluid.sample.echo","deadlineMillis":100,"futureField":"x"}"""
        val request = WireCodec.decodeRequest(raw)
        assertEquals(CapabilityId("fluid.sample.echo"), request.capabilityId)
    }

    @Test
    fun `status round trip preserves descriptor and identity`() {
        val status = CapabilityStatus(
            descriptor = descriptor,
            availability = Availability.Available,
            health = ProviderHealth.HEALTHY,
            verifiedIdentity = ProviderIdentity("app.fluid.sample.provider", "a".repeat(64), firstParty = true),
        )
        val decoded = WireCodec.decodeStatus(WireCodec.encodeStatus(status))
        assertEquals(status.descriptor.id, decoded.descriptor.id)
        assertEquals(status.descriptor.supportedContractVersions, decoded.descriptor.supportedContractVersions)
        assertEquals(status.availability, decoded.availability)
        assertEquals(status.verifiedIdentity, decoded.verifiedIdentity)
    }

    @Test
    fun `status round trip degraded availability`() {
        val status = CapabilityStatus(descriptor, Availability.Degraded("provider.slow"), ProviderHealth.DEGRADED, null)
        val decoded = WireCodec.decodeStatus(WireCodec.encodeStatus(status))
        assertEquals(Availability.Degraded("provider.slow"), decoded.availability)
    }

    @Test
    fun `event round trip`() {
        val event = EventEnvelope(
            type = EventEnvelope.CAPABILITY_AVAILABILITY_CHANGED,
            version = ContractVersion(1, 0),
            sequence = 7,
            emittedAtElapsedMillis = 1234,
            data = mapOf("capability" to "fluid.sample.echo"),
        )
        assertEquals(event, WireCodec.decodeEvent(WireCodec.encodeEvent(event)))
    }

    @Test
    fun `version codes round trip`() {
        val v = ContractVersion(2, 13)
        assertEquals(v, WireCodec.versionFromCode(WireCodec.versionCode(v)))
        assertEquals(null, WireCodec.versionFromCode(0))
    }

    @Test
    fun `oversized inbound payload with ignored fields is rejected before JSON parsing`() {
        val raw = """{"wireVersion":1,"capabilityId":"fluid.sample.echo","deadlineMillis":100,"futureField":"${"x".repeat(PayloadLimits.MAX_BINDER_PAYLOAD_BYTES + 1)}"}"""
        try {
            WireCodec.decodeRequest(raw)
            throw AssertionError("expected oversized inbound payload rejection")
        } catch (error: WireCodec.WireCodecException) {
            assertTrue(error.message!!.contains("Binder bound"))
        }
    }

    @Test
    fun `multi byte UTF8 payload cannot bypass inbound byte limit`() {
        val raw = """{"wireVersion":1,"capabilityId":"fluid.sample.echo","deadlineMillis":100,"futureField":"${"é".repeat(PayloadLimits.MAX_BINDER_PAYLOAD_BYTES / 2 + 1)}"}"""
        try {
            WireCodec.decodeRequest(raw)
            throw AssertionError("expected oversized UTF-8 payload rejection")
        } catch (error: WireCodec.WireCodecException) {
            assertTrue(error.message!!.contains("Binder bound"))
        }
    }

    @Test
    fun `multi byte UTF8 outbound payload cannot bypass Binder byte limit`() {
        val request = CapabilityRequest(
            capabilityId = CapabilityId("fluid.sample.echo"),
            arguments = (0 until 17).associate { "k$it" to "é".repeat(6_000) },
        )
        try {
            WireCodec.encodeRequest(request)
            throw AssertionError("expected oversized UTF-8 payload rejection")
        } catch (error: WireCodec.WireCodecException) {
            assertTrue(error.message!!.contains("Binder bound"))
        }
    }

    @Test(expected = WireCodec.WireCodecException::class)
    fun `oversized wire payload is rejected before binder`() {
        val request = CapabilityRequest(
            capabilityId = CapabilityId("fluid.sample.echo"),
            arguments = (0 until 40).associate { "k$it" to "x".repeat(6_000) },
        )
        WireCodec.encodeRequest(request) // arguments pass CapabilityRequest bounds but exceed wire bound
    }
}
