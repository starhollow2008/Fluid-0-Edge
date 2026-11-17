package app.fluid.core.service

import app.fluid.core.CapabilityId
import app.fluid.core.CapabilityRequest
import app.fluid.core.ErrorCategory
import app.fluid.core.FluidError

/** Prevents a serialized request from replacing the capability that was actually authorized. */
internal object CapabilityInvocationGuard {
    fun mismatchError(
        authorizedCapabilityId: CapabilityId,
        request: CapabilityRequest,
    ): FluidError? =
        if (request.capabilityId == authorizedCapabilityId) {
            null
        } else {
            FluidError(
                category = ErrorCategory.BAD_REQUEST,
                message = "Request capability does not match the authorized invocation target",
                code = "request.capability.mismatch",
            )
        }
}
