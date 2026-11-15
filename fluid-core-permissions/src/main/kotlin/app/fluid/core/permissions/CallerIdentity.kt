package app.fluid.core.permissions

import app.fluid.core.FluidScope

/**
 * Verified identity of the caller at the Binder boundary.
 *
 * Produced exclusively by [CallerIdentityVerifier] inside the service process. There is no
 * public constructor path for a client to assert an identity.
 */
data class CallerIdentity(
    val uid: Int,
    val packageName: String,
    val signingCertificateSha256: String?,
    /** True when the caller is the Core package itself (self-call, e.g. internal consumers). */
    val isSelf: Boolean,
)

/** Resolves Binder callers to verified identities. Fails closed on any ambiguity. */
interface CallerIdentityVerifier {
    /**
     * Verifies the caller of the current Binder transaction. Returns null when the caller
     * cannot be resolved unambiguously (fail closed).
     */
    fun verifyCurrentCaller(): CallerIdentity?
}

/**
 * Read/decision interface for Fluid scope policy. Mutation of grants is intentionally absent:
 * only the Core UI or user interaction may change grants (CORE.md §6). This interface is the
 * only path the service uses to make authorization decisions.
 */
interface PermissionStore {
    /** Effective policy for [scope] and [packageName], considering expiry and system state. */
    fun policyFor(packageName: String, scope: FluidScope): PermissionPolicyState

    /** Android permission this scope depends on, if any (checked inside the service). */
    fun androidPermissionFor(scope: FluidScope): String?

    /** Records a decision for the audit trail; must not influence future decisions. */
    fun audit(decision: AuditRecord)
}

/** Permission policy including expiry state for transient grants. */
data class PermissionPolicyState(
    val policy: app.fluid.core.PermissionPolicy,
    /** For ALLOW_ONCE already consumed, or expired grants; such states evaluate as DENIED. */
    val consumedOrExpired: Boolean = false,
)

/** One authorization decision; [Redaction]-applied before any transport or log. */
data class AuditRecord(
    val timestampMillis: Long,
    val callerPackage: String,
    val capabilityId: String,
    val scope: String,
    val decision: String,
    val reasonCode: String,
)

/**
 * Redaction rules for audit/log surfaces (CORE.md §10): stable codes only, no user content,
 * no raw arguments, no capability labels.
 */
object Redaction {
    private val SAFE_CODE = Regex("""[a-z0-9]+(\.[a-z0-9_]+)*""")

    fun safeCode(raw: String?): String? =
        raw?.takeIf { it.length <= 128 && SAFE_CODE.matches(it) }

    fun safePackage(raw: String): String =
        if (raw.length <= 200 && raw.all { it.isLetterOrDigit() || it == '.' || it == '_' }) raw else "pkg.redacted"
}
