package app.fluid.core

/**
 * Typed, versioned, bounded event envelope (CORE.md §7).
 *
 * Events are notifications, not commands. Payloads must not carry secrets or full message
 * contents by default; [data] holds small, purpose-bound key/value facts only. Retention of
 * missed events is bounded and reconciliation happens through state queries.
 */
data class EventEnvelope(
    /** Stable event type, e.g. `capability.availability.changed`. */
    val type: String,

    /** Event contract version for this [type]. */
    val version: ContractVersion,

    /** Monotonic sequence number per (service, type) stream for gap detection. */
    val sequence: Long,

    /** Wall-clock emit time, informational only; ordering follows [sequence]. */
    val emittedAtElapsedMillis: Long,

    /** Small redacted payload; values are facts, never instructions or secrets. */
    val data: Map<String, String> = emptyMap(),
) {
    init {
        require(type.matches(TYPE_PATTERN)) { "Event type must be dotted lowercase: $type" }
        require(data.size <= PayloadLimits.MAX_MAP_ENTRIES) { "Event payload exceeds entry bound" }
        require(data.values.all { it.length <= PayloadLimits.MAX_STRING_VALUE_LENGTH }) {
            "Event payload value exceeds size bound"
        }
    }

    companion object {
        private val TYPE_PATTERN = Regex("""[a-z]+(\.[a-z_.]+)+""")
        const val CAPABILITY_AVAILABILITY_CHANGED = "capability.availability.changed"
        const val APP_INSTALLED = "app.installed"
        const val MODEL_STATE_CHANGED = "model.state.changed"
        const val AUTHORIZATION_AUDIT = "authorization.audit"
    }
}

/**
 * Subscriber-side interest declaration. Delivery is lifecycle-aware: subscriptions bind to a
 * process lifecycle state and are dropped (not queued forever) when the process is gone.
 */
data class EventFilter(
    /** Event types of interest; empty means none (explicit opt-in, no wildcard). */
    val types: Set<String>,

    /** Scopes the subscriber already holds; events outside these scopes are not delivered. */
    val requiredScopes: Set<FluidScope> = emptySet(),
) {
    init {
        require(types.size <= MAX_TYPES) { "Too many subscribed event types" }
        require(requiredScopes.size <= MAX_SCOPES) { "Too many required event scopes" }
    }

    companion object {
        const val MAX_TYPES = 64
        const val MAX_SCOPES = 64
    }
}
