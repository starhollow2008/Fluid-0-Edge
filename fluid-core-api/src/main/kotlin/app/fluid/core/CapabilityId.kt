package app.fluid.core

/**
 * Globally namespaced identifier of a capability, e.g. `fluid.capture.qr.decode`.
 *
 * The identifier is a stable string contract, not a code entry point. It must match
 * `[a-z0-9]+(\.[a-z0-9_]+)+` with at least three segments and a total length of at most 128
 * characters. Capability identifiers are metadata: they never influence permission state and
 * must never be interpreted as executable instructions.
 */
@JvmInline
value class CapabilityId(val value: String) {
    init {
        require(value.matches(PATTERN)) {
            "CapabilityId must match $PATTERN_PATTERN but was: ${value.take(64)}"
        }
    }

    /** Dotted segments of the identifier, e.g. `[fluid, capture, qr, decode]`. */
    val segments: List<String> get() = value.split('.')

    companion object {
        const val MAX_LENGTH: Int = 128
        private const val PATTERN_PATTERN = """[a-z0-9]+(\.[a-z0-9_]+)+"""
        private val PATTERN = Regex(PATTERN_PATTERN)
    }
}
