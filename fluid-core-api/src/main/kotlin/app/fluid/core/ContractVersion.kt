package app.fluid.core

/**
 * Version of the Fluid Core IPC contract a peer speaks.
 *
 * Versioning rule (fail closed, stay compatible):
 * - Minor versions extend previous minors: a peer that supports N may receive additions tagged
 *   N.x. Unknown optional fields are ignored.
 * - A required version the peer does not support must produce a typed
 *   [UnsupportedContractVersionError], never a crash or silent fallback.
 */
data class ContractVersion(val major: Int, val minor: Int) : Comparable<ContractVersion> {

    init {
        require(major >= 1 && minor >= 0) { "ContractVersion must be >= 1.0, was $major.$minor" }
    }

    override fun compareTo(other: ContractVersion): Int =
        compareValuesBy(this, other, ContractVersion::major, ContractVersion::minor)

    override fun toString(): String = "$major.$minor"

    companion object {
        /** Contract version implemented by this artifact (service and client SDK ship together). */
        val CURRENT: ContractVersion = ContractVersion(1, 0)

        /** Oldest version the platform still negotiates against. */
        val OLDEST_SUPPORTED: ContractVersion = ContractVersion(1, 0)

        fun parse(raw: String): ContractVersion {
            val parts = raw.split('.')
            require(parts.size == 2) { "ContractVersion must be formatted major.minor, was: $raw" }
            return ContractVersion(parts[0].toInt(), parts[1].toInt())
        }
    }
}
