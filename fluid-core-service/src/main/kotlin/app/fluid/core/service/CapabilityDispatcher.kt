package app.fluid.core.service

import app.fluid.core.CapabilityDescriptor
import app.fluid.core.CapabilityRequest
import app.fluid.core.CapabilityResult

/**
 * Executes one capability invocation by talking to its provider package.
 *
 * The first implementation is the sample vertical slice's in-process dispatch table
 * ([SampleCapabilityDispatcher]); a full implementation resolves the provider's
 * declared component and binds it, keeping execution mode policy (local/system/network)
 * service-side.
 */
interface CapabilityDispatcher {
    fun dispatch(descriptor: CapabilityDescriptor, request: CapabilityRequest): CapabilityResult
}

/**
 * Reference dispatcher for the sample provider capabilities. The sample provider declares
 * `fluid.sample.echo` and `fluid.sample.reverse`; Core executes them inside the service
 * process because both are pure LOCAL functions of the request (no provider binding needed
 * for the vertical slice; the registry still verifies the provider package).
 */
class SampleCapabilityDispatcher : CapabilityDispatcher {

    override fun dispatch(descriptor: CapabilityDescriptor, request: CapabilityRequest): CapabilityResult {
        val text = request.arguments["text"] ?: return failure("text argument required", "arg.missing")
        if (text.length > MAX_INPUT_LENGTH) {
            return failure("input exceeds bound", "arg.oversized")
        }
        return when (request.capabilityId.value) {
            "fluid.sample.echo" -> CapabilityResult.Success(mapOf("echo" to text))
            "fluid.sample.reverse" -> CapabilityResult.Success(mapOf("reversed" to text.reversed()))
            "fluid.sample.large" -> CapabilityResult.ContentUri(
                uri = app.fluid.core.service.LargeContentHandoff.SAMPLE_URI,
                mimeType = app.fluid.core.service.LargeContentHandoff.SAMPLE_MIME,
                sizeBytes = app.fluid.core.service.LargeContentHandoff.SAMPLE_SIZE_BYTES,
            )
            else -> failure("unknown capability", "capability.unknown")
        }
    }

    private fun failure(message: String, code: String) = CapabilityResult.Failure(
        app.fluid.core.FluidError(app.fluid.core.ErrorCategory.BAD_REQUEST, message, code),
    )

    companion object {
        const val MAX_INPUT_LENGTH = 4 * 1024
    }
}

/**
 * Constants for the sample large-content handoff. The URI points at the sample provider's
 * exported content provider; the bytes never cross the Binder transaction.
 */
object LargeContentHandoff {
    const val SAMPLE_URI = "content://app.fluid.sample.provider.large/report.txt"
    const val SAMPLE_MIME = "text/plain"
    const val SAMPLE_SIZE_BYTES = 200 * 1024L
}
