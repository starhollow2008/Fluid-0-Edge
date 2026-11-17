package app.fluid.core.permissions

import android.content.Context
import android.content.pm.PackageManager
import app.fluid.core.CapabilityDescriptor
import app.fluid.core.ErrorCategory
import app.fluid.core.FluidError
import app.fluid.core.FluidScope
import app.fluid.core.ScopeDecision

/**
 * The single authorization gate inside the Core service.
 *
 * Evaluation order (all steps must pass; first failure wins, fail closed):
 * 1. caller identity verified at the Binder boundary (not by the client);
 * 2. caller's Android permissions for the scope's declared platform permission;
 * 3. caller's Fluid scope grant state (DENIED / expired ALLOW_ONCE / foreground-only checks);
 * 4. provider enablement for third parties.
 *
 * A model, tool output or capability metadata can never reach a grant decision: there is no
 * code path from metadata to policy mutation. The only writer of grants is user interaction
 * in Core's own UI, which is outside this module's API surface.
 */
class ScopeEnforcer(
    private val context: Context,
    private val verifier: CallerIdentityVerifier,
    private val store: PermissionStore,
    /**
     * Injectable only to make OS permission revocation deterministic in tests. Production
     * always re-queries PackageManager for every invocation.
     */
    private val androidPermissionChecker: (permission: String, packageName: String) -> Boolean = { permission, packageName ->
        context.packageManager.checkPermission(permission, packageName) == PackageManager.PERMISSION_GRANTED
    },
) {

    /**
     * Decides whether the current Binder caller may invoke [descriptor].
     *
     * Identity is verified here from the Binder boundary — never taken from arguments — so
     * no code path can inject an identity. [foregroundNow] reports whether the calling
     * package is in foreground use (required for ALLOW_WHILE_IN_USE). [providerEnabled]
     * is the service's enablement-store fact for third-party descriptors.
     *
     * Decisions are audited by the service, not here, so the gate stays side-effect free.
     */
    fun check(
        descriptor: CapabilityDescriptor,
        foregroundNow: Boolean,
        providerEnabled: Boolean = true,
    ): ScopeDecision {
        // 1. Identity: unresolved caller is an immediate fail-closed rejection.
        val identity = verifier.verifyCurrentCaller() ?: return denied(
            ErrorCategory.UNTRUSTED_CALLER,
            "Caller identity could not be verified",
            code = "caller.unverified",
        )

        // 2. Provider enablement for third parties (fact from the service's store, not from
        // any caller- or metadata-supplied value). Providers themselves are always allowed.
        if (descriptor.requiresUserEnablement && !identity.isSelf &&
            identity.packageName != descriptor.providerPackage && !providerEnabled
        ) {
            return denied(
                ErrorCategory.PERMISSION_DENIED,
                "Provider requires user enablement",
                code = "provider.disabled",
            )
        }

        return checkScopes(identity, descriptor.requiredScopes, foregroundNow)
    }

    /**
     * Checks event-subscription or other scope sets using the same service-side identity and
     * Android/Fluid permission policy as capability invocation.
     */
    fun checkScopes(requiredScopes: Set<FluidScope>, foregroundNow: Boolean): ScopeDecision {
        val identity = verifier.verifyCurrentCaller() ?: return denied(
            ErrorCategory.UNTRUSTED_CALLER,
            "Caller identity could not be verified",
            code = "caller.unverified",
        )
        return checkScopes(identity, requiredScopes, foregroundNow)
    }

    private fun checkScopes(
        identity: CallerIdentity,
        requiredScopes: Collection<FluidScope>,
        foregroundNow: Boolean,
    ): ScopeDecision {
        for (scope in requiredScopes) {
            val decision = checkScope(identity, scope, foregroundNow)
            if (decision is ScopeDecision.Denied) return decision
        }
        return ScopeDecision.Allowed
    }

    private fun checkScope(identity: CallerIdentity, scope: FluidScope, foregroundNow: Boolean): ScopeDecision {
        // 2. Android permission backing this scope, checked with the caller's package/uid.
        val androidPermission = store.androidPermissionFor(scope)
        if (androidPermission != null && !identity.isSelf) {
            val granted = try {
                androidPermissionChecker(androidPermission, identity.packageName)
            } catch (e: Exception) {
                false // Unknown package: fail closed.
            }
            if (!granted) {
                return denied(
                    ErrorCategory.PERMISSION_DENIED,
                    "Android permission not granted to caller",
                    code = "android.permission.missing",
                )
            }
        }

        // 3. Fluid scope policy state.
        val state = store.policyFor(identity.packageName, scope)
        return when {
            state.consumedOrExpired -> denied(
                ErrorCategory.PERMISSION_DENIED,
                "Scope grant expired or already consumed",
                code = "scope.expired",
            )
            state.policy == app.fluid.core.PermissionPolicy.DENIED -> denied(
                ErrorCategory.PERMISSION_DENIED,
                "Scope denied by user policy",
                code = "scope.denied",
            )
            state.policy == app.fluid.core.PermissionPolicy.ALLOW_ONCE -> denied(
                ErrorCategory.PERMISSION_DENIED,
                "Single-use grant not present for this invocation",
                code = "scope.once.absent",
            )
            state.policy == app.fluid.core.PermissionPolicy.ALLOW_WHILE_IN_USE && !foregroundNow -> denied(
                ErrorCategory.PERMISSION_DENIED,
                "Foreground-only grant but caller is in background",
                code = "scope.background",
            )
            else -> ScopeDecision.Allowed
        }
    }

    private fun denied(category: ErrorCategory, message: String, code: String): ScopeDecision =
        ScopeDecision.Denied(FluidError(category = category, message = message, code = code))
}
