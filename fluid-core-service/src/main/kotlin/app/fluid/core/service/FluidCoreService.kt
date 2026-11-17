package app.fluid.core.service

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import app.fluid.core.CapabilityId
import app.fluid.core.CapabilityRequest
import app.fluid.core.CapabilityResult
import app.fluid.core.CapabilityStatus
import app.fluid.core.ContractVersion
import app.fluid.core.ErrorCategory
import app.fluid.core.EventEnvelope
import app.fluid.core.FluidError
import app.fluid.core.ICoreCallback
import app.fluid.core.IFluidCoreService
import app.fluid.core.wire.WireCodec
import app.fluid.core.events.AuditEventFactory
import app.fluid.core.events.EventHub
import app.fluid.core.permissions.CallerIdentity
import app.fluid.core.permissions.CallerIdentityVerifier
import app.fluid.core.permissions.Redaction
import app.fluid.core.permissions.ScopeEnforcer
import app.fluid.core.registry.CapabilityRegistry
import app.fluid.core.registry.ManifestProviderMetadataSource
import java.util.concurrent.atomic.AtomicLong

/**
 * Fluid Core service: the platform's Binder boundary (CORE.md §5).
 *
 * Every call passes through the same pipeline:
 *   verify caller → resolve capability → check availability → enforce scopes →
 *   dispatch → encode bounded result.
 *
 * No call path loads an AI model, performs disk/network work on the Binder thread, or
 * trusts any client-provided metadata. Failures are typed errors; the service never throws
 * across the boundary except for framework-level DeadObject conditions.
 */
class FluidCoreService : Service() {

    private lateinit var verifier: CallerIdentityVerifier
    private lateinit var enforcer: ScopeEnforcer
    private lateinit var registry: CapabilityRegistry
    private lateinit var dispatcher: CapabilityDispatcher
    private lateinit var eventHub: EventHub

    private val eventSequence = AtomicLong(0)
    private val startedAtElapsed = AtomicLong(0)

    override fun onCreate() {
        super.onCreate()
        val metadataSource = ManifestProviderMetadataSource(this)
        val config = ServiceRegistryConfig(this)
        registry = CapabilityRegistry(metadataSource, config)
        verifier = PackageCallerIdentityVerifier(this)
        enforcer = ScopeEnforcer(this, verifier, ServicePermissionStore(this))
        dispatcher = SampleCapabilityDispatcher()
        eventHub = EventHub()

        startedAtElapsed.set(android.os.SystemClock.elapsedRealtime())
        registry.refreshFirstPartyProviders()
    }

    override fun onBind(intent: Intent?): IBinder = binder

    private val binder = object : IFluidCoreService.Stub() {

        override fun getServiceContractVersion(): Int = WireCodec.versionCode(ContractVersion.CURRENT)

        override fun negotiateContract(clientVersions: IntArray?): Int {
            if (clientVersions == null) return 0
            // Fail closed: agree only on a version this service fully supports.
            val supported = listOf(ContractVersion.CURRENT, ContractVersion.OLDEST_SUPPORTED)
                .map { WireCodec.versionCode(it) }
                .toSet()
            return clientVersions
                .sortedDescending()
                .firstOrNull { it in supported }
                ?: 0
        }

        override fun listCapabilities(): MutableList<String> {
            val identity = verifier.verifyCurrentCaller()
                ?: return mutableListOf() // Unverifiable caller sees nothing at all.
            return registry.listAll()
                .filter { registry.isVisibleToCaller(it, identity.packageName, enabledThirdParties()) }
                .map { it.descriptor.id.value }
                .toMutableList()
        }

        override fun getCapabilityStatus(capabilityId: String?): String? {
            if (capabilityId == null) return null
            val identity = verifier.verifyCurrentCaller() ?: return null
            val id = try {
                CapabilityId(capabilityId)
            } catch (e: IllegalArgumentException) {
                return null
            }
            val status = registry.findById(id) ?: return null
            if (!registry.isVisibleToCaller(status, identity.packageName, enabledThirdParties())) return null
            return try {
                WireCodec.encodeStatus(status)
            } catch (e: Exception) {
                null
            }
        }

        override fun invokeCapability(
            capabilityId: String?,
            serializedRequest: String?,
            callback: ICoreCallback?,
        ): String {
            // 1. Verify caller (Binder uid/package) — the only identity source.
            val identity = verifier.verifyCurrentCaller()
                ?: return encodeFailure(
                    FluidError(ErrorCategory.UNTRUSTED_CALLER, "Caller identity could not be verified", "caller.unverified"),
                )

            // 2. Resolve the capability descriptor from the registry (metadata only).
            val id = try {
                CapabilityId(requireNotNull(capabilityId) { "capabilityId required" })
            } catch (e: Exception) {
                return encodeFailure(FluidError(ErrorCategory.BAD_REQUEST, "Malformed capability id", "capability.malformed"))
            }
            val status = registry.findById(id)
                ?: return encodeFailure(FluidError(ErrorCategory.CAPABILITY_UNAVAILABLE, "Capability is not registered", "capability.unknown"))

            // 3. Availability check.
            if (status.availability !is app.fluid.core.Availability.Available) {
                return encodeFailure(
                    FluidError(ErrorCategory.CAPABILITY_UNAVAILABLE, "Capability is currently unavailable", "capability.unavailable"),
                )
            }

            // 4. Enforce Android permission + Fluid scope policy inside the service.
            //    The enforcer re-verifies identity from the Binder boundary itself; the
            //    service supplies only environment facts (foreground, enablement).
            val decision = enforcer.check(
                status.descriptor,
                foregroundNow = isCallerForeground(identity),
                providerEnabled = status.descriptor.providerPackage in enabledThirdParties(),
            )
            audit(decision, identity)

            if (decision is app.fluid.core.ScopeDecision.Denied) {
                return encodeFailure(decision.error)
            }

            // 5. Decode bounded request; malformed payloads are typed failures.
            val request = try {
                if (serializedRequest == null) throw WireCodec.WireCodecException("empty request")
                WireCodec.decodeRequest(serializedRequest)
            } catch (e: WireCodec.WireCodecException) {
                return encodeFailure(FluidError(ErrorCategory.BAD_REQUEST, "Malformed request payload", "request.malformed"))
            }

            // The Binder method's capability ID is the authorization target. The
            // serialized request must not be able to substitute a different dispatcher ID
            // after the service has checked the original descriptor's scopes.
            CapabilityInvocationGuard.mismatchError(id, request)?.let { error ->
                return encodeFailure(error)
            }

            // 6. Dispatch. Local fast path only; long work would return a job envelope.
            val result = try {
                dispatcher.dispatch(status.descriptor, request)
            } catch (e: Exception) {
                CapabilityResult.Failure(
                    FluidError(ErrorCategory.PROVIDER_FAILURE, "Capability execution failed", "provider.error"),
                )
            }

            return try {
                WireCodec.encodeResult(result)
            } catch (e: Exception) {
                encodeFailure(FluidError(ErrorCategory.PROVIDER_FAILURE, "Result encoding failed", "result.encode"))
            }
        }

        override fun subscribeEvents(types: MutableList<String>?, requiredScopesJoined: String?, callback: ICoreCallback?): Boolean {
            if (types == null || callback == null) return false
            if (types.size > app.fluid.core.EventFilter.MAX_TYPES) return false
            if (types.any { it.length > MAX_EVENT_TYPE_LENGTH || !EVENT_TYPE_PATTERN.matches(it) }) return false
            if ((requiredScopesJoined?.length ?: 0) > MAX_EVENT_SCOPE_LIST_LENGTH) return false

            val identity = verifier.verifyCurrentCaller() ?: return false
            val requestedScopes = requiredScopesJoined
                ?.split(',')
                ?.filter { it.isNotBlank() }
                ?: emptyList()
            if (requestedScopes.size > app.fluid.core.EventFilter.MAX_SCOPES) return false

            val scopes = requestedScopes.map {
                try {
                    app.fluid.core.FluidScope(it.trim())
                } catch (e: IllegalArgumentException) {
                    return false
                }
            }.toSet()

            // requiredScopes is client input, not proof of a grant. Verify the caller's
            // current Android/Fluid grants before storing the filter.
            val scopeDecision = enforcer.checkScopes(
                requiredScopes = scopes,
                foregroundNow = isCallerForeground(identity),
            )
            if (scopeDecision is app.fluid.core.ScopeDecision.Denied) return false

            val handle = eventHub.subscribe(
                app.fluid.core.EventFilter(types = types.toSet(), requiredScopes = scopes),
            ) { envelope ->
                try {
                    callback.onEvent(WireCodec.encodeEvent(envelope))
                    true
                } catch (e: Exception) {
                    false // Dead binder: drop subscription; client reconnects.
                }
            }
            return handle.subscription.active
        }

        override fun unsubscribeEvents() {
            val identity = verifier.verifyCurrentCaller() ?: return
            eventHub.pruneInactive()
            // Note: per-caller unsubscribe requires mapping uid→subscription; the client
            // drops its subscription when it dies (dead sink detection handles it).
        }
    }

    private fun encodeFailure(error: FluidError): String =
        try {
            WireCodec.encodeResult(CapabilityResult.Failure(error))
        } catch (e: Exception) {
            // Even error encoding must stay bounded; fall back to a minimal typed failure.
            """{"wireVersion":1,"kind":"failure","errorCategory":"BAD_REQUEST","errorMessage":"internal"}"""
        }

    private fun isCallerForeground(identity: CallerIdentity): Boolean =
        try {
            val am = getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
            am.runningAppProcesses?.any {
                it.pid == android.os.Binder.getCallingPid() &&
                    it.importance <= android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
            } ?: false
        } catch (e: Exception) {
            false // Fail closed on background check failure.
        }

    /** Redacted audit record + bounded audit event publication. */
    private fun audit(decision: app.fluid.core.ScopeDecision, identity: CallerIdentity) {
        val reasonCode = when (decision) {
            is app.fluid.core.ScopeDecision.Allowed -> "allowed"
            is app.fluid.core.ScopeDecision.Denied -> Redaction.safeCode(decision.error.code) ?: "denied"
        }
        val category = if (identity.isSelf || identity.uid <= FIRST_PARTY_UID_THRESHOLD) "first_party" else "third_party"
        val event = AuditEventFactory.authorizationAudit(
            callerIsFirstParty = category == "first_party",
            decision = if (decision is app.fluid.core.ScopeDecision.Allowed) "allowed" else "denied",
            reasonCode = reasonCode,
            sequence = eventSequence.incrementAndGet(),
            nowMillis = android.os.SystemClock.elapsedRealtime(),
        )
        eventHub.publish(event)
    }

    private fun enabledThirdParties(): Set<String> =
        getSharedPreferences(PREFS, MODE_PRIVATE)
            .getStringSet(PREF_ENABLED_THIRD_PARTIES, emptySet())
            .orEmpty()

    /** Registry config backed by service-private preferences for third-party pins. */
    private class ServiceRegistryConfig(private val context: Context) :
        app.fluid.core.registry.FirstPartyRegistryConfig {
        override val providerPackages: Set<String> = FIRST_PARTY_PROVIDERS

        private val trustPolicy = ProviderTrustPolicy(
            isReleaseBuild = BuildConfig.IS_RELEASE_BUILD,
            releasePins = ProviderTrustPolicy.parseReleasePins(BuildConfig.RELEASE_FIRST_PARTY_PINS),
            debugFingerprintProvider = ::installedSigningFingerprint,
        )

        override fun expectedFingerprint(packageName: String): String? {
            if (packageName in providerPackages) {
                return trustPolicy.expectedFingerprint(packageName)
            }

            // Third-party trust is based on a pin captured when the user enabled the provider.
            // Never use the installed package's current certificate as its own expected value.
            val preferences = context.getSharedPreferences(PREFS, MODE_PRIVATE)
            val enabledPackages = preferences
                .getStringSet(PREF_ENABLED_THIRD_PARTIES, emptySet())
                .orEmpty()
            val persistedPin = preferences.getString("pin.$packageName", null)
            val pins = persistedPin?.let { mapOf(packageName to it) }.orEmpty()
            return ThirdPartyProviderPinPolicy.expectedFingerprint(
                packageName = packageName,
                enabledPackages = enabledPackages,
                persistedPins = pins,
            )
        }

        /**
         * Debug-only fallback. ProviderTrustPolicy guarantees this callback is never invoked
         * in release builds; release trust comes exclusively from validated build-time pins.
         */
        private fun installedSigningFingerprint(packageName: String): String? = try {
            val signatures = context.packageManager.getPackageInfo(
                packageName,
                android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES,
            ).signingInfo?.apkContentsSigners
            signatures?.firstOrNull()?.toByteArray()?.let { bytes ->
                java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
                    .joinToString("") { "%02x".format(it) }
            }
        } catch (e: Exception) {
            null
        }

        private val thirdPartyPinLock = Any()

        override fun recordThirdPartyPin(packageName: String, fingerprint: String) {
            val preferences = context.getSharedPreferences(PREFS, MODE_PRIVATE)
            val enabledPackages = preferences
                .getStringSet(PREF_ENABLED_THIRD_PARTIES, emptySet())
                .orEmpty()
            if (packageName !in enabledPackages) return

            synchronized(thirdPartyPinLock) {
                val key = "pin.$packageName"
                val existingPin = preferences.getString(key, null)
                val initialPin = ThirdPartyProviderPinPolicy.pinOnInitialEnablement(
                    existingPin = existingPin,
                    observedFingerprint = fingerprint,
                ) ?: return
                if (existingPin == null) {
                    // An established pin is immutable here. Trust reset/key rotation needs a
                    // separate explicit flow and must not happen as a side effect of re-enable.
                    preferences.edit().putString(key, initialPin).apply()
                }
            }
        }
    }

    /** Binder caller → unique, package-bound signing identity. */
    private class PackageCallerIdentityVerifier(private val context: Context) : CallerIdentityVerifier {
        override fun verifyCurrentCaller(): CallerIdentity? {
            val uid = android.os.Binder.getCallingUid()
            val packages = context.packageManager.getPackagesForUid(uid) ?: return null

            // A UID that maps to multiple packages is ambiguous: never choose the first package.
            val packageName = packages.singleOrNull() ?: return null
            val fingerprint = signingCertificateSha256(packageName) ?: return null

            return BinderCallerIdentityResolver.resolve(
                uid = uid,
                processUid = android.os.Process.myUid(),
                ownPackage = context.packageName,
                packagesForUid = packages,
                signingCertificateSha256 = fingerprint,
            )
        }

        private fun signingCertificateSha256(packageName: String): String? = try {
            val signatures = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                context.packageManager.getPackageInfo(
                    packageName,
                    android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES,
                ).signingInfo?.apkContentsSigners
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(
                    packageName,
                    android.content.pm.PackageManager.GET_SIGNATURES,
                ).signatures
            }
            val signer = signatures?.singleOrNull() ?: return null
            java.security.MessageDigest.getInstance("SHA-256")
                .digest(signer.toByteArray())
                .joinToString("") { "%02x".format(it) }
        } catch (_: Exception) {
            null
        }
    }

    /** Permission store: Android permission mapping + Fluid policy from private storage. */
    private class ServicePermissionStore(private val context: Context) :
        app.fluid.core.permissions.PermissionStore {
        override fun policyFor(
            packageName: String,
            scope: app.fluid.core.FluidScope,
        ): app.fluid.core.permissions.PermissionPolicyState {
            val prefs = context.getSharedPreferences(PREFS, MODE_PRIVATE)
            val stored = prefs.getString("policy.$packageName.${scope.value}", null)
                ?: return app.fluid.core.permissions.PermissionPolicyState(app.fluid.core.PermissionPolicy.DENIED)
            val policy = try {
                app.fluid.core.PermissionPolicy.valueOf(stored)
            } catch (e: IllegalArgumentException) {
                app.fluid.core.PermissionPolicy.DENIED
            }
            return app.fluid.core.permissions.PermissionPolicyState(policy)
        }

        override fun androidPermissionFor(scope: app.fluid.core.FluidScope): String? =
            AndroidPermissionForScope.resolve(scope)

        override fun audit(decision: app.fluid.core.permissions.AuditRecord) {
            // Audit records are persisted only in debug builds for developer inspection.
        }
    }

    companion object {
        const val PREFS = "fluid-core-service"
        const val PREF_ENABLED_THIRD_PARTIES = "enabled_third_parties"

        /** First-party provider packages compiled into this build. */
        val FIRST_PARTY_PROVIDERS = setOf("app.fluid.sample.provider")

        /** UID threshold below which packages are considered platform/first-party. */
        const val FIRST_PARTY_UID_THRESHOLD = 10_000

        private const val MAX_EVENT_TYPE_LENGTH = 128
        private const val MAX_EVENT_SCOPE_LIST_LENGTH = 8 * 1024
        private val EVENT_TYPE_PATTERN = Regex("""[a-z]+(\\.[a-z_.]+)+""")
    }
}
