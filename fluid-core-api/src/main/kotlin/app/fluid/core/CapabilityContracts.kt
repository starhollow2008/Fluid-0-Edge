package app.fluid.core

/**
 * Declarative description of a capability a provider offers.
 *
 * A descriptor is metadata only. Nothing in it is interpreted as an instruction; the service
 * uses it for discovery, permission scoping and health tracking. Unknown optional fields
 * received from a newer peer are ignored.
 */
data class CapabilityDescriptor(
    /** Stable namespaced identifier, e.g. `fluid.sample.echo`. */
    val id: CapabilityId,

    /** Provider package that executes the capability. */
    val providerPackage: String,

    /** Contract versions the provider can speak, newest first. */
    val supportedContractVersions: List<ContractVersion>,

    /** Fluid scopes a caller must hold before invocation. */
    val requiredScopes: List<FluidScope>,

    /** Where execution happens; drives service-side policy. */
    val executionMode: ExecutionMode,

    /** User-facing label, redacted from logs and audit events. */
    val label: String? = null,

    /** Optional deep-link route into the provider's own UI. */
    val route: String? = null,

    /** Whether this descriptor requires an explicit user opt-in (third-party providers). */
    val requiresUserEnablement: Boolean = false,
) {
    init {
        require(supportedContractVersions.isNotEmpty()) { "At least one contract version required" }
        require(providerPackage.matches(ProviderIdentity.PACKAGE_REGEX)) {
            "Invalid provider package: $providerPackage"
        }
    }

    companion object {
        // Shared with ProviderIdentity; duplicated as regex constant to avoid a compile cycle.
        internal val PACKAGE_REGEX = Regex("""[a-zA-Z][a-zA-Z0-9_]*(\.[a-zA-Z][a-zA-Z0-9_]*)+""")
    }
}

/**
 * Base type for capability invocation results.
 *
 * Payloads crossing Binder stay small (see [PayloadLimits]). Large content moves by
 * content URI or file descriptor, referenced from a [CapabilityResult.ContentUri] result.
 */
sealed interface CapabilityResult {
    /** Small, structured success payload. */
    data class Success(val data: Map<String, String>) : CapabilityResult

    /** Handoff for large content: the provider serves [uri] to the authorized caller. */
    data class ContentUri(val uri: String, val mimeType: String, val sizeBytes: Long) : CapabilityResult

    /** Typed failure; [error] carries the stable category for programmatic handling. */
    data class Failure(val error: FluidError) : CapabilityResult
}

/**
 * Explicit error categories. Every failure crossing the boundary maps to one of these;
 * messages must be readable and must never contain user content or secrets.
 */
enum class ErrorCategory {
    /** Caller lacks a required Fluid scope. */
    PERMISSION_DENIED,

    /** Caller identity failed verification (package, signature or enablement). */
    UNTRUSTED_CALLER,

    /** Requested contract version is not supported by the peer. */
    UNSUPPORTED_VERSION,

    /** Capability ID is unknown to the registry or currently unavailable. */
    CAPABILITY_UNAVAILABLE,

    /** Malformed request (bad argument, oversized payload, missing field). */
    BAD_REQUEST,

    /** Provider failed while executing; details live in provider logs, not the error. */
    PROVIDER_FAILURE,

    /** Operation did not finish before its deadline. */
    TIMED_OUT,

    /** Operation was cancelled by the caller or by lifecycle policy. */
    CANCELLED,
}

/** Stable, typed error carrying a category and a redacted, human-readable message. */
data class FluidError(
    val category: ErrorCategory,
    val message: String,
    /** Optional stable machine code, e.g. `scope.contacts.read.denied`. Never free text. */
    val code: String? = null,
) {
    init {
        require(message.length <= MAX_MESSAGE_LENGTH) { "Error message exceeds redaction bound" }
        require(code == null || code.matches(CODE_PATTERN)) { "Error code must be stable dotted name" }
    }

    companion object {
        const val MAX_MESSAGE_LENGTH = 300
        private val CODE_PATTERN = Regex("""[a-z0-9]+(\.[a-z0-9_]+)*""")
    }
}
