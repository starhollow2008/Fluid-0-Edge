package app.fluid.core

/**
 * Where a capability executes. The service uses this to apply network/foreground policy and
 * to warn users appropriately.
 */
enum class ExecutionMode {
    /** Runs fully inside the provider package; no system or network authority. */
    LOCAL,

    /** Uses platform-privileged APIs (for example foreground service or system settings). */
    SYSTEM,

    /** Requires network access; subject to privacy defaults and connectivity policy. */
    NETWORK,
}

/** Coarse availability of a capability, reconciled from registry health signals. */
sealed interface Availability {
    data object Available : Availability

    /** Capability is known but currently not usable; [reason] is a stable machine code. */
    data class Unavailable(val reason: String) : Availability

    /** Capability is usable with reduced function; [detail] is a stable machine code. */
    data class Degraded(val detail: String) : Availability
}

/** Liveness/health tracked by the registry for a provider. */
enum class ProviderHealth { HEALTHY, UNRESPONSIVE, DEGRADED, UNKNOWN }

/**
 * Identity of a provider package as verified by the registry.
 *
 * [signingCertificateSha256] is the lowercase hex SHA-256 of the provider's signing
 * certificate. The registry accepts a provider only when the package name, certificate and
 * signing policy all match its records; mismatch is a fail-closed rejection, not a downgrade.
 */
data class ProviderIdentity(
    val packageName: String,
    val signingCertificateSha256: String,
    val firstParty: Boolean,
) {
    init {
        require(packageName.matches(PACKAGE_REGEX)) { "Invalid package name: $packageName" }
        require(signingCertificateSha256.matches(FINGERPRINT_REGEX)) {
            "Signing fingerprint must be 64 lowercase hex characters"
        }
    }

    companion object {
        /** Shared package-name pattern for other contract types validating package names. */
        internal val PACKAGE_REGEX = Regex("""[a-zA-Z][a-zA-Z0-9_]*(\.[a-zA-Z][a-zA-Z0-9_]*)+""")
        private val FINGERPRINT_REGEX = Regex("""[0-9a-f]{64}""")
    }
}
