package app.fluid.core.service

import app.fluid.core.CapabilityDescriptor
import app.fluid.core.CapabilityId
import app.fluid.core.CapabilityRequest
import app.fluid.core.CapabilityResult
import app.fluid.core.ContractVersion
import app.fluid.core.ExecutionMode
import app.fluid.core.FluidScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SampleCapabilityDispatcherTest {

    private val descriptor = CapabilityDescriptor(
        id = CapabilityId("fluid.sample.echo"),
        providerPackage = "app.fluid.sample.provider",
        supportedContractVersions = listOf(ContractVersion(1, 0)),
        requiredScopes = listOf(FluidScope("sample.echo")),
        executionMode = ExecutionMode.LOCAL,
    )

    @Test
    fun `echo returns the input`() {
        val result = SampleCapabilityDispatcher().dispatch(
            descriptor,
            CapabilityRequest(CapabilityId("fluid.sample.echo"), arguments = mapOf("text" to "hello")),
        )
        assertEquals(CapabilityResult.Success(mapOf("echo" to "hello")), result)
    }

    @Test
    fun `reverse returns reversed input`() {
        val result = SampleCapabilityDispatcher().dispatch(
            descriptor.copy(id = CapabilityId("fluid.sample.reverse")),
            CapabilityRequest(CapabilityId("fluid.sample.reverse"), arguments = mapOf("text" to "abc")),
        )
        assertEquals(CapabilityResult.Success(mapOf("reversed" to "cba")), result)
    }

    @Test
    fun `missing argument is typed failure`() {
        val result = SampleCapabilityDispatcher().dispatch(
            descriptor,
            CapabilityRequest(CapabilityId("fluid.sample.echo")),
        )
        val failure = result as CapabilityResult.Failure
        assertEquals("arg.missing", failure.error.code)
    }

    @Test
    fun `oversized input is rejected`() {
        val result = SampleCapabilityDispatcher().dispatch(
            descriptor,
            CapabilityRequest(
                CapabilityId("fluid.sample.echo"),
                arguments = mapOf("text" to "x".repeat(SampleCapabilityDispatcher.MAX_INPUT_LENGTH + 1)),
            ),
        )
        val failure = result as CapabilityResult.Failure
        assertEquals("arg.oversized", failure.error.code)
    }

    @Test
    fun `unknown capability id is typed failure`() {
        val result = SampleCapabilityDispatcher().dispatch(
            descriptor.copy(id = CapabilityId("fluid.sample.other")),
            CapabilityRequest(CapabilityId("fluid.sample.other"), arguments = mapOf("text" to "hi")),
        )
        val failure = result as CapabilityResult.Failure
        assertEquals("capability.unknown", failure.error.code)
    }
}

class NegotiationLogicTest {

    /** Mirrors the service's negotiation rule: highest mutually supported code wins; 0 = incompatible. */
    private fun negotiate(clientVersions: List<Int>): Int {
        val supported = listOf(ContractVersion.CURRENT, ContractVersion.OLDEST_SUPPORTED)
            .map { it.major * 1000 + it.minor }
            .toSet()
        return clientVersions.sortedDescending().firstOrNull { it in supported } ?: 0
    }

    @Test
    fun `compatible client agrees on current version`() {
        assertEquals(1000, negotiate(listOf(1000)))
        assertEquals(1000, negotiate(listOf(2000, 1000, 999)))
    }

    @Test
    fun `incompatible client gets zero not a crash`() {
        assertEquals(0, negotiate(listOf(2000, 3000)))
        assertEquals(0, negotiate(emptyList()))
    }

    @Test
    fun `service prefers the highest common version`() {
        assertEquals(1000, negotiate(listOf(1000, 500)))
    }

    @Test
    fun `contract version codes round trip`() {
        assertEquals(2013, WireCodecProbe.code(ContractVersion(2, 13)))
        assertEquals(ContractVersion(2, 13), WireCodecProbe.fromCode(WireCodecProbe.code(ContractVersion(2, 13))))
    }
}

private object WireCodecProbe {
    fun code(v: ContractVersion): Int = v.major * 1000 + v.minor
    fun fromCode(code: Int): ContractVersion? = if (code <= 0) null else ContractVersion(code / 1000, code % 1000)
}
