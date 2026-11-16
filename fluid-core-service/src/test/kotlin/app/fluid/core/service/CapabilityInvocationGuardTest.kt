package app.fluid.core.service

import app.fluid.core.CapabilityId
import app.fluid.core.CapabilityRequest
import app.fluid.core.ErrorCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CapabilityInvocationGuardTest {
    @Test
    fun `matching capability ID is accepted`() {
        val id = CapabilityId("fluid.sample.echo")
        val request = CapabilityRequest(capabilityId = id)
        assertNull(CapabilityInvocationGuard.mismatchError(id, request))
    }

    @Test
    fun `request cannot substitute another capability after authorization`() {
        val request = CapabilityRequest(capabilityId = CapabilityId("fluid.sample.large"))
        val error = CapabilityInvocationGuard.mismatchError(
            authorizedCapabilityId = CapabilityId("fluid.sample.echo"),
            request = request,
        )

        assertEquals(ErrorCategory.BAD_REQUEST, error?.category)
        assertEquals("request.capability.mismatch", error?.code)
    }
}
