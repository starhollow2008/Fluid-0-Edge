package app.fluid.core.wire

import app.fluid.core.Availability
import app.fluid.core.CapabilityDescriptor
import app.fluid.core.CapabilityId
import app.fluid.core.CapabilityRequest
import app.fluid.core.CapabilityResult
import app.fluid.core.CapabilityStatus
import app.fluid.core.ContractVersion
import app.fluid.core.ErrorCategory
import app.fluid.core.EventEnvelope
import app.fluid.core.ExecutionMode
import app.fluid.core.FluidError
import app.fluid.core.FluidScope
import app.fluid.core.ProviderHealth
import app.fluid.core.ProviderIdentity
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Wire codecs for the Binder boundary.
 *
 * Design rules:
 * - unknown optional fields from a newer peer are ignored (`ignoreUnknownKeys`);
 * - a malformed or oversized wire payload is a typed [BAD_REQUEST]-style failure, never a
 *   crash inside the service;
 * - payloads above [PayloadLimits.MAX_BINDER_PAYLOAD_BYTES] are rejected here so oversized
 *   data can never reach Binder serialization.
 */
object WireCodec {

    /** Schema version of the wire format itself, independent of the negotiated contract. */
    const val WIRE_SCHEMA_VERSION: Int = 1

    val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    // ---- request ----

    @Serializable
    data class RequestWire(
        val wireVersion: Int,
        val capabilityId: String,
        val idempotencyKey: String? = null,
        val deadlineMillis: Long,
        val arguments: Map<String, String> = emptyMap(),
    )

    @Throws(WireCodecException::class)
    fun encodeRequest(request: CapabilityRequest): String =
        checked {
            json.encodeToString(
                RequestWire(
                    wireVersion = WIRE_SCHEMA_VERSION,
                    capabilityId = request.capabilityId.value,
                    idempotencyKey = request.idempotencyKey,
                    deadlineMillis = request.deadlineMillis,
                    arguments = request.arguments,
                ),
            )
        }

    @Throws(WireCodecException::class)
    fun decodeRequest(raw: String): CapabilityRequest {
        val wire = parseOrThrow<RequestWire>(raw)
        requireWire(wire.wireVersion)
        return CapabilityRequest(
            capabilityId = CapabilityId(wire.capabilityId),
            idempotencyKey = wire.idempotencyKey,
            deadlineMillis = wire.deadlineMillis,
            arguments = wire.arguments,
        )
    }

    // ---- result ----

    @Serializable
    private data class ResultWire(
        val wireVersion: Int,
        val kind: String,
        val data: Map<String, String> = emptyMap(),
        val uri: String? = null,
        val mimeType: String? = null,
        val sizeBytes: Long? = null,
        val errorCategory: String? = null,
        val errorMessage: String? = null,
        val errorCode: String? = null,
    )

    @Throws(WireCodecException::class)
    fun encodeResult(result: CapabilityResult): String = checked {
        val wire = when (result) {
            is CapabilityResult.Success ->
                ResultWire(WIRE_SCHEMA_VERSION, "success", data = result.data)
            is CapabilityResult.ContentUri ->
                ResultWire(WIRE_SCHEMA_VERSION, "content", uri = result.uri, mimeType = result.mimeType, sizeBytes = result.sizeBytes)
            is CapabilityResult.Failure ->
                ResultWire(
                    WIRE_SCHEMA_VERSION, "failure",
                    errorCategory = result.error.category.name,
                    errorMessage = result.error.message,
                    errorCode = result.error.code,
                )
        }
        json.encodeToString(wire)
    }

    @Throws(WireCodecException::class)
    fun decodeResult(raw: String): CapabilityResult {
        val wire = parseOrThrow<ResultWire>(raw)
        requireWire(wire.wireVersion)
        return when (wire.kind) {
            "success" -> CapabilityResult.Success(wire.data)
            "content" -> CapabilityResult.ContentUri(
                uri = checkNotNull(wire.uri) { "content result missing uri" },
                mimeType = checkNotNull(wire.mimeType) { "content result missing mimeType" },
                sizeBytes = checkNotNull(wire.sizeBytes) { "content result missing sizeBytes" },
            )
            "failure" -> CapabilityResult.Failure(
                FluidError(
                    category = enumValueOrDefault(wire.errorCategory),
                    message = checkNotNull(wire.errorMessage) { "failure result missing message" },
                    code = wire.errorCode,
                )
            )
            else -> throw WireCodecException("Unknown result kind: ${wire.kind}")
        }
    }

    // ---- status ----

    @Serializable
    private data class StatusWire(
        val wireVersion: Int,
        val descriptor: DescriptorWire,
        val availabilityState: String,
        val availabilityReason: String? = null,
        val health: String,
        val identityPackage: String? = null,
        val identityFingerprint: String? = null,
        val identityFirstParty: Boolean = false,
    )

    @Serializable
    private data class DescriptorWire(
        val id: String,
        val providerPackage: String,
        val versions: List<String>,
        val scopes: List<String>,
        val executionMode: String,
        val label: String? = null,
        val route: String? = null,
        val requiresUserEnablement: Boolean = false,
    )

    fun encodeStatus(status: CapabilityStatus): String = checked {
        json.encodeToString(
            StatusWire(
            wireVersion = WIRE_SCHEMA_VERSION,
            descriptor = DescriptorWire(
                id = status.descriptor.id.value,
                providerPackage = status.descriptor.providerPackage,
                versions = status.descriptor.supportedContractVersions.map { it.toString() },
                scopes = status.descriptor.requiredScopes.map { it.value },
                executionMode = status.descriptor.executionMode.name,
                label = status.descriptor.label,
                route = status.descriptor.route,
                requiresUserEnablement = status.descriptor.requiresUserEnablement,
            ),
            availabilityState = when (val a = status.availability) {
                is Availability.Available -> "available"
                is Availability.Unavailable -> "unavailable"
                is Availability.Degraded -> "degraded"
            },
            availabilityReason = when (val a = status.availability) {
                is Availability.Unavailable -> a.reason
                is Availability.Degraded -> a.detail
                Availability.Available -> null
            },
            health = status.health.name,
            identityPackage = status.verifiedIdentity?.packageName,
            identityFingerprint = status.verifiedIdentity?.signingCertificateSha256,
            identityFirstParty = status.verifiedIdentity?.firstParty ?: false,
            ),
        )
    }

    @Throws(WireCodecException::class)
    fun decodeStatus(raw: String): CapabilityStatus {
        val wire = parseOrThrow<StatusWire>(raw)
        requireWire(wire.wireVersion)
        val d = wire.descriptor
        return CapabilityStatus(
            descriptor = CapabilityDescriptor(
                id = CapabilityId(d.id),
                providerPackage = d.providerPackage,
                supportedContractVersions = d.versions.map { ContractVersion.parse(it) },
                requiredScopes = d.scopes.map { FluidScope(it) },
                executionMode = enumValueOrDefault(d.executionMode),
                label = d.label,
                route = d.route,
                requiresUserEnablement = d.requiresUserEnablement,
            ),
            availability = when (wire.availabilityState) {
                "available" -> Availability.Available
                "unavailable" -> Availability.Unavailable(wire.availabilityReason ?: "unknown")
                "degraded" -> Availability.Degraded(wire.availabilityReason ?: "unknown")
                else -> Availability.Unavailable("unknown.state")
            },
            health = enumValueOrDefault(wire.health),
            verifiedIdentity = wire.identityPackage?.let { pkg ->
                ProviderIdentity(
                    packageName = pkg,
                    signingCertificateSha256 = wire.identityFingerprint ?: "0".repeat(64),
                    firstParty = wire.identityFirstParty,
                )
            },
        )
    }

    // ---- events ----

    @Serializable
    private data class EventWire(
        val wireVersion: Int,
        val type: String,
        val version: String,
        val sequence: Long,
        val emittedAtElapsedMillis: Long,
        val data: Map<String, String> = emptyMap(),
    )

    fun encodeEvent(envelope: EventEnvelope): String = checked {
        json.encodeToString(
            EventWire(
                wireVersion = WIRE_SCHEMA_VERSION,
                type = envelope.type,
                version = envelope.version.toString(),
                sequence = envelope.sequence,
                emittedAtElapsedMillis = envelope.emittedAtElapsedMillis,
                data = envelope.data,
            ),
        )
    }

    @Throws(WireCodecException::class)
    fun decodeEvent(raw: String): EventEnvelope {
        val wire = parseOrThrow<EventWire>(raw)
        requireWire(wire.wireVersion)
        return EventEnvelope(
            type = wire.type,
            version = ContractVersion.parse(wire.version),
            sequence = wire.sequence,
            emittedAtElapsedMillis = wire.emittedAtElapsedMillis,
            data = wire.data,
        )
    }

    // ---- version negotiation payload ----

    /** Negotiation happens through AIDL int codes; this helper converts them. */
    fun versionCode(version: ContractVersion): Int = version.major * 1000 + version.minor

    fun versionFromCode(code: Int): ContractVersion? {
        if (code <= 0) return null
        return ContractVersion(code / 1000, code % 1000)
    }

    // ---- helpers ----

    private inline fun <reified T> parseOrThrow(raw: String): T {
        // Apply the same hard byte bound to inbound messages as to outbound encodings.
        // Checking the UTF-8 byte size (not String.length) prevents multi-byte text from
        // bypassing the limit. The conversion is bounded to a Binder-sized payload.
        if (raw.toByteArray(Charsets.UTF_8).size > app.fluid.core.PayloadLimits.MAX_BINDER_PAYLOAD_BYTES) {
            throw WireCodecException("Wire payload exceeds Binder bound")
        }
        return try {
            json.decodeFromString<T>(raw)
        } catch (e: WireCodecException) {
            throw e
        } catch (e: SerializationException) {
            throw WireCodecException("Malformed wire payload", e)
        } catch (e: IllegalArgumentException) {
            throw WireCodecException("Malformed wire payload", e)
        }
    }

    private fun requireWire(version: Int) {
        if (version > WIRE_SCHEMA_VERSION) {
            throw WireCodecException("Wire schema $version is newer than supported $WIRE_SCHEMA_VERSION")
        }
    }

    private inline fun checked(block: () -> String): String =
        try {
            val raw = block()
            require(raw.toByteArray(Charsets.UTF_8).size <= app.fluid.core.PayloadLimits.MAX_BINDER_PAYLOAD_BYTES) {
                "Wire payload exceeds Binder bound"
            }
            raw
        } catch (e: WireCodecException) {
            throw e
        } catch (e: SerializationException) {
            throw WireCodecException("Payload not serializable", e)
        } catch (e: IllegalArgumentException) {
            throw WireCodecException("Payload rejected: ${e.message?.take(120)}", e)
        }

    private inline fun <reified T : Enum<T>> enumValueOrDefault(name: String?): T =
        enumValues<T>().firstOrNull { it.name == name }
            ?: throw WireCodecException("Unknown enum value: $name")

    /** Typed failure for anything wrong at the wire layer; callers map it to [ErrorCategory]. */
    class WireCodecException(message: String, cause: Throwable? = null) : Exception(message, cause)
}
