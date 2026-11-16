package app.fluid.core.registry

import app.fluid.core.Availability
import app.fluid.core.CapabilityDescriptor
import app.fluid.core.CapabilityId
import app.fluid.core.CapabilityStatus
import app.fluid.core.EventEnvelope
import app.fluid.core.ContractVersion
import app.fluid.core.ProviderHealth
import app.fluid.core.ProviderIdentity
import java.util.concurrent.ConcurrentHashMap

/**
 * In-memory capability registry owned by the Core service process.
 *
 * Responsibilities (CORE.md §4):
 * - registers capabilities from *verified* provider declarations only;
 * - verifies package identity (installed + signing certificate matches the record the
 *   provider registered with, or a first-party pin);
 * - tracks availability/health and supported contract versions;
 * - keeps descriptors strictly as metadata: nothing here executes provider code.
 *
 * Identity policy: a provider's fingerprint must match the fingerprint recorded at
 * registration. For first-party providers the fingerprint comes from the build-time pin
 * ([FirstPartyRegistryConfig]); for third-party providers it is captured at first
 * registration *after* the user enables the provider.
 */
class CapabilityRegistry(
    private val metadataSource: ProviderMetadataSource,
    private val firstPartyConfig: FirstPartyRegistryConfig,
    private val clock: () -> Long = System::currentTimeMillis,
) {

    /** Immutable snapshot of one registered capability. */
    data class Entry(
        val descriptor: CapabilityDescriptor,
        val identity: ProviderIdentity,
        val availability: Availability,
        val health: ProviderHealth,
        val registeredAtMillis: Long,
    )

    private val capabilities = ConcurrentHashMap<String, Entry>()
    private val revokedPackages = ConcurrentHashMap.newKeySet<String>()

    /** Observers notified on availability changes (service fans these out as events). */
    private val availabilityListeners = mutableListOf<(CapabilityId, Availability) -> Unit>()

    fun addAvailabilityListener(listener: (CapabilityId, Availability) -> Unit) {
        availabilityListeners.add(listener)
    }

    /**
     * Rescans all configured first-party provider packages, re-verifies identity and
     * refreshes descriptors. Called at service startup and on package change events.
     * Listeners fire once per changed capability; the service fans these out as events.
     *
     * @return list of descriptors whose availability changed.
     */
    fun refreshFirstPartyProviders(): List<Pair<CapabilityId, Availability>> {
        val changed = mutableListOf<Pair<CapabilityId, Availability>>()
        for (pkg in firstPartyConfig.providerPackages) {
            changed += refreshProvider(pkg, expectFirstParty = true)
        }
        changed.forEach { (id, availability) ->
            availabilityListeners.forEach { listener -> listener(id, availability) }
        }
        return changed
    }

    /**
     * Registers a third-party provider after the user enabled it. The signing certificate
     * is captured at enablement and pinned thereafter; later mismatches fail closed.
     */
    fun registerThirdPartyProvider(packageName: String): Boolean {
        if (packageName in firstPartyConfig.providerPackages) return false
        val fingerprint = metadataSource.signingCertificateSha256(packageName) ?: return false

        // The config captures this certificate only on first explicit user enablement.
        // It must preserve any existing pin; a reinstalled package with a different signer
        // is rejected until a separate, explicit trust-reset/key-rotation flow is performed.
        firstPartyConfig.recordThirdPartyPin(packageName, fingerprint)
        refreshProvider(packageName, expectFirstParty = false)
        return capabilities.values.any { entry ->
            entry.descriptor.providerPackage == packageName &&
                entry.identity.signingCertificateSha256 == fingerprint &&
                entry.availability is Availability.Available
        }
    }

    /** Removes all capabilities of a package (uninstall, revoke, disable). */
    fun removeProvider(packageName: String) {
        val removed = capabilities.keys.filter { key ->
            capabilities[key]?.descriptor?.providerPackage == packageName
        }
        removed.forEach { key -> revoke(key) }
    }

    /**
     * Re-verifies one provider package. Identity mismatch or missing declaration revokes
     * the package's capabilities (fail closed).
     */
    private fun refreshProvider(packageName: String, expectFirstParty: Boolean): List<Pair<CapabilityId, Availability>> {
        val changed = mutableListOf<Pair<CapabilityId, Availability>>()

        if (packageName in revokedPackages) {
            return changed
        }

        val declaration = metadataSource.readDeclaration(packageName)
        if (declaration == null) {
            changed += revokeAllOf(packageName, "provider.missing")
            return changed
        }

        val fingerprint = metadataSource.signingCertificateSha256(packageName)
        val expected = firstPartyConfig.expectedFingerprint(packageName)
        if (fingerprint == null || expected == null || !fingerprint.equals(expected, ignoreCase = false)) {
            changed += revokeAllOf(packageName, "identity.mismatch")
            return changed
        }

        val identity = ProviderIdentity(
            packageName = packageName,
            signingCertificateSha256 = fingerprint,
            firstParty = expectFirstParty,
        )

        val parsed = declaration.rawCapabilities.mapNotNull { raw ->
            when (val outcome = CapabilitySpecParser.parse(packageName, expectFirstParty, raw.spec)) {
                is CapabilitySpecParser.ParseOutcome.Ok -> outcome.capability.descriptor
                is CapabilitySpecParser.ParseOutcome.Rejected -> null // logged upstream; fail per-entry
            }
        }

        val previous = capabilities.values.filter { it.descriptor.providerPackage == packageName }
        val previousById = previous.associateBy { it.descriptor.id.value }
        val now = clock()

        for (descriptor in parsed) {
            val before = previousById[descriptor.id.value]?.availability ?: Availability.Unavailable("provider.new")
            val after = Availability.Available
            val entry = Entry(
                descriptor = descriptor,
                identity = identity,
                availability = after,
                health = ProviderHealth.HEALTHY,
                registeredAtMillis = previousById[descriptor.id.value]?.registeredAtMillis ?: now,
            )
            capabilities[descriptor.id.value] = entry
            if (before != after) {
                changed += descriptor.id to after
            }
        }

        // Drop stale entries: capabilities the provider no longer declares.
        val declaredIds = parsed.map { it.id.value }.toSet()
        previousById.keys.filter { it !in declaredIds }.forEach { key ->
            capabilities.remove(key)
            changed += CapabilityId(key) to Availability.Unavailable("capability.removed")
        }

        return changed
    }

    private fun revokeAllOf(packageName: String, reason: String): List<Pair<CapabilityId, Availability>> {
        val changed = mutableListOf<Pair<CapabilityId, Availability>>()
        capabilities.values
            .filter { it.descriptor.providerPackage == packageName }
            .forEach { entry ->
                val unavailable = Availability.Unavailable(reason)
                if (entry.availability != unavailable) {
                    capabilities[entry.descriptor.id.value] = entry.copy(availability = unavailable, health = ProviderHealth.UNRESPONSIVE)
                    changed += entry.descriptor.id to unavailable
                }
            }
        return changed
    }

    private fun revoke(capabilityKey: String) {
        capabilities.remove(capabilityKey)
    }

    /** Discovery by stable namespaced ID (CORE.md §4). */
    fun findById(id: CapabilityId): CapabilityStatus? {
        val entry = capabilities[id.value] ?: return null
        return CapabilityStatus(
            descriptor = entry.descriptor,
            availability = entry.availability,
            health = entry.health,
            verifiedIdentity = entry.identity,
        )
    }

    /** All capabilities visible to any caller; callers filter by enablement policy. */
    fun listAll(): List<CapabilityStatus> =
        capabilities.values
            .sortedBy { it.descriptor.id.value }
            .map { entry ->
                CapabilityStatus(entry.descriptor, entry.availability, entry.health, entry.identity)
            }

    /** Health updates come from provider liveness probes, never from callers or metadata. */
    fun updateHealth(id: CapabilityId, health: ProviderHealth) {
        capabilities[id.value]?.let { entry ->
            capabilities[id.value] = entry.copy(health = health)
        }
    }

    /** Marks availability; used by the service after failed provider dispatch. */
    fun markAvailability(id: CapabilityId, availability: Availability) {
        capabilities[id.value]?.let { entry ->
            if (entry.availability != availability) {
                capabilities[id.value] = entry.copy(availability = availability)
                availabilityListeners.forEach { listener -> listener(id, availability) }
            }
        }
    }

    /** True when a caller may see/execute this capability under current enablement policy. */
    fun isVisibleToCaller(status: CapabilityStatus, callerPackage: String, enabledThirdParties: Set<String>): Boolean {
        val isFirstParty = status.verifiedIdentity?.firstParty == true
        if (isFirstParty) return true
        return status.descriptor.providerPackage in enabledThirdParties
    }

    companion object {
        /** Builds an audit event for an availability change; payload is redacted by design. */
        fun availabilityEvent(id: CapabilityId, availability: Availability, sequence: Long, now: Long): EventEnvelope =
            EventEnvelope(
                type = EventEnvelope.CAPABILITY_AVAILABILITY_CHANGED,
                version = ContractVersion.CURRENT,
                sequence = sequence,
                emittedAtElapsedMillis = now,
                data = mapOf(
                    "capability" to id.value,
                    "state" to when (availability) {
                        is Availability.Available -> "available"
                        is Availability.Unavailable -> "unavailable"
                        is Availability.Degraded -> "degraded"
                    },
                ),
            )
    }
}

/**
 * Build-time configuration for first-party provider pins and third-party pin storage.
 * The service wires a real implementation backed by its private storage.
 */
interface FirstPartyRegistryConfig {
    val providerPackages: Set<String>

    /** Expected signing fingerprint for [packageName], or null when unknown. */
    fun expectedFingerprint(packageName: String): String?

    /**
     * Persists the first third-party pin captured after explicit user enablement.
     * Implementations must preserve an existing pin; silent replacement is not key rotation.
     */
    fun recordThirdPartyPin(packageName: String, fingerprint: String)
}
