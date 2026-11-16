package app.fluid.core.permissions

import android.content.Context
import app.fluid.core.CapabilityDescriptor
import app.fluid.core.CapabilityId
import app.fluid.core.ContractVersion
import app.fluid.core.ErrorCategory
import app.fluid.core.ExecutionMode
import app.fluid.core.FluidScope
import app.fluid.core.PermissionPolicy
import app.fluid.core.ScopeDecision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ScopeEnforcerTest {

    private lateinit var context: Context

    private val echoDescriptor = CapabilityDescriptor(
        id = CapabilityId("fluid.sample.echo"),
        providerPackage = "app.fluid.sample.provider",
        supportedContractVersions = listOf(ContractVersion(1, 0)),
        requiredScopes = listOf(FluidScope("sample.echo")),
        executionMode = ExecutionMode.LOCAL,
        label = "Echo",
    )

    private fun caller(packageName: String = "app.fluid.sample.client") = CallerIdentity(
        uid = 10_001,
        packageName = packageName,
        signingCertificateSha256 = "a".repeat(64),
        isSelf = false,
    )

    /** Store with per-package policy map and optional Android permission mapping. */
    private inner class TestStore(
        private val policies: Map<String, PermissionPolicyState> = emptyMap(),
        private val androidPermission: String? = null,
    ) : PermissionStore {
        val audits = mutableListOf<AuditRecord>()
        override fun policyFor(packageName: String, scope: FluidScope): PermissionPolicyState =
            policies["$packageName:${scope.value}"] ?: PermissionPolicyState(PermissionPolicy.DENIED)

        override fun androidPermissionFor(scope: FluidScope): String? = androidPermission

        override fun audit(decision: AuditRecord) {
            audits += decision
        }
    }

    private fun enforcer(
        identity: CallerIdentity?,
        store: PermissionStore,
    ): ScopeEnforcer {
        val verifier = object : CallerIdentityVerifier {
            override fun verifyCurrentCaller(): CallerIdentity? = identity
        }
        return ScopeEnforcer(context, verifier, store)
    }

    @Before
    fun setUp() {
        context = androidx.test.core.app.ApplicationProvider.getApplicationContext()
    }

    @Test
    fun `unverified caller is rejected fail-closed`() {
        val decision = enforcer(null, TestStore()).check(echoDescriptor, foregroundNow = true)
        val error = (decision as ScopeDecision.Denied).error
        assertEquals(ErrorCategory.UNTRUSTED_CALLER, error.category)
        assertEquals("caller.unverified", error.code)
    }

    @Test
    fun `unknown package fails android permission layer fail-closed`() {
        // Caller package is not installed in this environment: checkPermission must deny.
        val store = TestStore(
            policies = mapOf("app.fluid.sample.client:sample.echo" to PermissionPolicyState(PermissionPolicy.ALLOW_PERSISTENT)),
            androidPermission = "android.permission.INTERNET",
        )
        val decision = enforcer(caller(), store).check(echoDescriptor, foregroundNow = true)
        val error = (decision as ScopeDecision.Denied).error
        assertEquals("android.permission.missing", error.code)
    }

    @Test
    fun `android permission held by installed caller passes layer two`() {
        // The test app itself holds INTERNET (declared in the module manifest) and is installed.
        val selfPackage = context.packageName
        val store = TestStore(
            policies = mapOf("$selfPackage:sample.echo" to PermissionPolicyState(PermissionPolicy.ALLOW_PERSISTENT)),
            androidPermission = "android.permission.INTERNET",
        )
        val decision = enforcer(caller(selfPackage), store).check(echoDescriptor, foregroundNow = true)
        assertEquals(ScopeDecision.Allowed, decision)
    }

    @Test
    fun `Android runtime permission revocation is rechecked on every invocation`() {
        val packageName = context.packageName
        val store = TestStore(
            policies = mapOf(
                "$packageName:sample.echo" to PermissionPolicyState(PermissionPolicy.ALLOW_PERSISTENT),
            ),
            androidPermission = "android.permission.CAMERA",
        )
        var permissionGranted = true
        val verifier = object : CallerIdentityVerifier {
            override fun verifyCurrentCaller(): CallerIdentity = caller(packageName)
        }
        val enforcer = ScopeEnforcer(
            context = context,
            verifier = verifier,
            store = store,
            androidPermissionChecker = { _, _ -> permissionGranted },
        )

        assertEquals(ScopeDecision.Allowed, enforcer.check(echoDescriptor, foregroundNow = true))

        // Simulate Android revoking the runtime permission while the Fluid scope remains granted.
        permissionGranted = false
        val revoked = enforcer.check(echoDescriptor, foregroundNow = true)
        val error = (revoked as ScopeDecision.Denied).error
        assertEquals("android.permission.missing", error.code)
    }

    @Test
    fun `denied fluid scope rejects with typed error`() {
        val decision = enforcer(caller(), TestStore()).check(echoDescriptor, foregroundNow = true)
        val error = (decision as ScopeDecision.Denied).error
        assertEquals(ErrorCategory.PERMISSION_DENIED, error.category)
        assertEquals("scope.denied", error.code)
    }

    @Test
    fun `persistent grant without android requirement allows`() {
        val store = TestStore(
            policies = mapOf("app.fluid.sample.client:sample.echo" to PermissionPolicyState(PermissionPolicy.ALLOW_PERSISTENT)),
        )
        val decision = enforcer(caller(), store).check(echoDescriptor, foregroundNow = true)
        assertEquals(ScopeDecision.Allowed, decision)
    }

    @Test
    fun `event subscription scope checks use the current caller grants`() {
        val scope = FluidScope("contacts.read")
        val allowedStore = TestStore(
            policies = mapOf(
                "app.fluid.sample.client:contacts.read" to
                    PermissionPolicyState(PermissionPolicy.ALLOW_PERSISTENT),
            ),
        )
        assertEquals(
            ScopeDecision.Allowed,
            enforcer(caller(), allowedStore).checkScopes(setOf(scope), foregroundNow = true),
        )

        val denied = enforcer(caller(), TestStore())
            .checkScopes(setOf(scope), foregroundNow = true)
        val error = (denied as ScopeDecision.Denied).error
        assertEquals("scope.denied", error.code)
    }

    @Test
    fun `revoked persistent scope grant is denied on the next invocation`() {
        val key = "app.fluid.sample.client:sample.echo"
        val policies = mutableMapOf(
            key to PermissionPolicyState(PermissionPolicy.ALLOW_PERSISTENT),
        )
        val store = object : PermissionStore {
            override fun policyFor(packageName: String, scope: FluidScope): PermissionPolicyState =
                policies["$packageName:${scope.value}"]
                    ?: PermissionPolicyState(PermissionPolicy.DENIED)

            override fun androidPermissionFor(scope: FluidScope): String? = null
            override fun audit(decision: AuditRecord) = Unit
        }
        val enforcer = enforcer(caller(), store)

        assertEquals(
            ScopeDecision.Allowed,
            enforcer.check(echoDescriptor, foregroundNow = true),
        )

        // Simulate user revocation in Core's grant store between independent Binder calls.
        policies[key] = PermissionPolicyState(PermissionPolicy.DENIED)
        val revoked = enforcer.check(echoDescriptor, foregroundNow = true)

        val error = (revoked as ScopeDecision.Denied).error
        assertEquals("scope.denied", error.code)
    }

    @Test
    fun `allow_while_in_use fails in background`() {
        val store = TestStore(
            policies = mapOf("app.fluid.sample.client:sample.echo" to PermissionPolicyState(PermissionPolicy.ALLOW_WHILE_IN_USE)),
        )
        val decision = enforcer(caller(), store).check(echoDescriptor, foregroundNow = false)
        val error = (decision as ScopeDecision.Denied).error
        assertEquals("scope.background", error.code)
    }

    @Test
    fun `allow_while_in_use passes in foreground`() {
        val store = TestStore(
            policies = mapOf("app.fluid.sample.client:sample.echo" to PermissionPolicyState(PermissionPolicy.ALLOW_WHILE_IN_USE)),
        )
        val decision = enforcer(caller(), store).check(echoDescriptor, foregroundNow = true)
        assertEquals(ScopeDecision.Allowed, decision)
    }

    @Test
    fun `consumed single-use grant fails closed`() {
        val store = TestStore(
            policies = mapOf(
                "app.fluid.sample.client:sample.echo" to
                    PermissionPolicyState(PermissionPolicy.ALLOW_ONCE, consumedOrExpired = true),
            ),
        )
        val decision = enforcer(caller(), store).check(echoDescriptor, foregroundNow = true)
        val error = (decision as ScopeDecision.Denied).error
        assertEquals("scope.expired", error.code)
    }

    @Test
    fun `third-party provider without enablement is rejected`() {
        val thirdPartyDescriptor = echoDescriptor.copy(requiresUserEnablement = true)
        val store = TestStore(
            policies = mapOf("app.fluid.sample.client:sample.echo" to PermissionPolicyState(PermissionPolicy.ALLOW_PERSISTENT)),
        )
        val decision = enforcer(caller(), store).check(thirdPartyDescriptor, foregroundNow = true, providerEnabled = false)
        val error = (decision as ScopeDecision.Denied).error
        assertEquals("provider.disabled", error.code)
    }

    @Test
    fun `provider invoking own capability skips enablement`() {
        val thirdPartyDescriptor = echoDescriptor.copy(requiresUserEnablement = true)
        val providerCaller = caller(packageName = "app.fluid.sample.provider")
        val store = TestStore(
            policies = mapOf("app.fluid.sample.provider:sample.echo" to PermissionPolicyState(PermissionPolicy.ALLOW_PERSISTENT)),
        )
        val decision = enforcer(providerCaller, store).check(thirdPartyDescriptor, foregroundNow = true)
        assertEquals(ScopeDecision.Allowed, decision)
    }

    @Test
    fun `error messages never contain package or user content`() {
        val decision = enforcer(caller(), TestStore()).check(echoDescriptor, foregroundNow = true)
        val error = (decision as ScopeDecision.Denied).error
        assertTrue(!error.message.contains("app.fluid.sample.client"))
        assertTrue(Redaction.safeCode(error.code) != null)
    }

    @Test
    fun `redaction rejects unsafe codes`() {
        assertEquals("scope.denied", Redaction.safeCode("scope.denied"))
        assertNull(Redaction.safeCode("drop table users; --"))
        assertEquals("pkg.redacted", Redaction.safePackage("../etc/passwd"))
        assertEquals(null, Redaction.safeCode(null))
    }

    @Test
    fun `multiple scopes require all to pass`() {
        val multiScope = echoDescriptor.copy(requiredScopes = listOf(FluidScope("sample.echo"), FluidScope("sample.extra")))
        val store = TestStore(
            policies = mapOf("app.fluid.sample.client:sample.echo" to PermissionPolicyState(PermissionPolicy.ALLOW_PERSISTENT)),
        )
        val decision = enforcer(caller(), store).check(multiScope, foregroundNow = true)
        // sample.extra is not granted -> denied.
        assertEquals(ScopeDecision.Denied::class, decision::class)
    }
}
