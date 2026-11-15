package app.fluid.core.registry

import app.fluid.core.CapabilityDescriptor
import app.fluid.core.CapabilityId
import app.fluid.core.ContractVersion
import app.fluid.core.ExecutionMode
import app.fluid.core.FluidScope

/**
 * Parses raw capability spec strings from provider manifests into validated descriptors.
 *
 * Spec format (single line, pipe-separated fields):
 * `id | contract-versions | scopes | executionMode | label?`
 *
 * Example:
 * `fluid.sample.echo|1.0,1.1|sample.echo|local|Echo`
 *
 * Security posture: every field is validated; a malformed spec rejects that capability only
 * and the parser reports why. No field is ever interpreted as code — labels are metadata.
 */
object CapabilitySpecParser {

    data class ParsedCapability(
        val descriptor: CapabilityDescriptor,
    )

    sealed interface ParseOutcome {
        data class Ok(val capability: ParsedCapability) : ParseOutcome
        data class Rejected(val reason: String) : ParseOutcome
    }

    private const val FIELD_SEPARATOR = "|"
    private const val VERSION_SEPARATOR = ","
    private const val SCOPE_SEPARATOR = ","

    fun parse(packageName: String, firstParty: Boolean, raw: String): ParseOutcome {
        val fields = raw.split(FIELD_SEPARATOR).map { it.trim() }
        if (fields.size < 4 || fields.size > 5) {
            return ParseOutcome.Rejected("expected 4 or 5 pipe-separated fields, got ${fields.size}")
        }
        val (idField, versionsField, scopesField, modeField) = fields
        val label = fields.getOrNull(4)?.takeIf { it.isNotEmpty() }

        val id = try {
            CapabilityId(idField)
        } catch (e: IllegalArgumentException) {
            return ParseOutcome.Rejected("invalid capability id: ${e.message?.take(80)}")
        }

        // Third-party providers must be explicitly user-enabled (CORE.md §4).
        val requiresUserEnablement = !firstParty

        val versions = versionsField.split(VERSION_SEPARATOR).mapNotNull { part ->
            val trimmed = part.trim()
            if (trimmed.isEmpty()) return@mapNotNull null
            try {
                ContractVersion.parse(trimmed)
            } catch (e: IllegalArgumentException) {
                return ParseOutcome.Rejected("invalid contract version '$trimmed'")
            }
        }
        if (versions.isEmpty()) {
            return ParseOutcome.Rejected("no contract versions declared")
        }

        val scopes = scopesField.split(SCOPE_SEPARATOR).mapNotNull { part ->
            val trimmed = part.trim()
            if (trimmed.isEmpty()) return@mapNotNull null
            try {
                FluidScope(trimmed)
            } catch (e: IllegalArgumentException) {
                return ParseOutcome.Rejected("invalid scope '$trimmed'")
            }
        }

        val mode = when (modeField.lowercase()) {
            "local" -> ExecutionMode.LOCAL
            "system" -> ExecutionMode.SYSTEM
            "network" -> ExecutionMode.NETWORK
            else -> return ParseOutcome.Rejected("unknown execution mode '$modeField'")
        }

        return try {
            ParseOutcome.Ok(
                ParsedCapability(
                    CapabilityDescriptor(
                        id = id,
                        providerPackage = packageName,
                        supportedContractVersions = versions.sortedDescending(),
                        requiredScopes = scopes,
                        executionMode = mode,
                        label = label,
                        requiresUserEnablement = requiresUserEnablement,
                    ),
                ),
            )
        } catch (e: IllegalArgumentException) {
            ParseOutcome.Rejected("descriptor rejected: ${e.message?.take(80)}")
        }
    }
}
