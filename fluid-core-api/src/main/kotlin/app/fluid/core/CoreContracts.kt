package app.fluid.core

/**
 * Request to invoke a capability. Requests are small and validated on the service side;
 * the service never trusts client-side validation.
 */
data class CapabilityRequest(
    val capabilityId: CapabilityId,

    /** Caller-chosen idempotency key; duplicate replays within the window return the same result. */
    val idempotencyKey: String? = null,

    /** Deadline in milliseconds from dispatch; service cancels work that exceeds it. */
    val deadlineMillis: Long = DEFAULT_DEADLINE_MILLIS,

    /** Small structured arguments; large content belongs in content URIs. */
    val arguments: Map<String, String> = emptyMap(),
) {
    init {
        require(arguments.size <= PayloadLimits.MAX_MAP_ENTRIES) { "Too many arguments" }
        require(arguments.keys.all { it.length <= 128 }) { "Argument key exceeds bound" }
        require(arguments.values.all { it.length <= PayloadLimits.MAX_STRING_VALUE_LENGTH }) {
            "Argument value exceeds bound; use a content URI for large content"
        }
        require(deadlineMillis in 1..MAX_DEADLINE_MILLIS) { "Deadline out of range: $deadlineMillis" }
        require(idempotencyKey == null || idempotencyKey.length <= 128) { "Idempotency key exceeds bound" }
    }

    companion object {
        const val DEFAULT_DEADLINE_MILLIS = 15_000L
        const val MAX_DEADLINE_MILLIS = 60_000L
    }
}

/** Snapshot of a capability's registry state as returned by discovery. */
data class CapabilityStatus(
    val descriptor: CapabilityDescriptor,
    val availability: Availability,
    val health: ProviderHealth,
    val verifiedIdentity: ProviderIdentity?,
)

/** Result of contract negotiation during client bind. */
sealed interface NegotiationResult {
    /** Service accepted [agreed] (the intersection of client and service versions). */
    data class Agreed(val agreed: ContractVersion) : NegotiationResult

    /** Service rejected the client's version set; [supported] lists what it does support. */
    data class Unsupported(val supported: List<ContractVersion>) : NegotiationResult
}

/**
 * A permission decision request as evaluated inside the service. Clients can only *ask*;
 * grants are produced exclusively by user interaction or policy inside Core. There is no
 * client-side API that mutates policy (CORE.md §6).
 */
data class ScopeCheckRequest(
    val capabilityId: CapabilityId,
    val scope: FluidScope,
)

/** Outcome of a service-side scope check; audit events are emitted for every decision. */
sealed interface ScopeDecision {
    data object Allowed : ScopeDecision

    data class Denied(val error: FluidError) : ScopeDecision
}
