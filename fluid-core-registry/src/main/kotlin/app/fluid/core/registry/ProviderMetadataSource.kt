package app.fluid.core.registry

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Bundle

/**
 * Source of provider declarations and signing identity for a package.
 *
 * Declarations live in the provider's own manifest (meta-data under [FLUID_CAPABILITIES_KEY])
 * so the source-owner application remains authoritative for what it offers; Core only reads
 * and verifies. All values are treated as untrusted metadata.
 */
interface ProviderMetadataSource {
    /**
     * Reads the declaration for [packageName], or null when the package is not installed or
     * declares nothing.
     */
    fun readDeclaration(packageName: String): ProviderDeclaration?

    /** Returns the lowercase hex SHA-256 of the package's signing certificate, or null. */
    fun signingCertificateSha256(packageName: String): String?

    companion object {
        const val FLUID_CAPABILITIES_KEY = "app.fluid.core.CAPABILITIES"
        const val PROVIDER_COMPONENT_KEY = "app.fluid.core.PROVIDER_COMPONENT"
        const val FIRST_PARTY_KEY = "app.fluid.core.FIRST_PARTY"
    }
}

/**
 * Raw, untrusted declaration parsed from a provider manifest. Every field is validated
 * before a capability is registered; a single malformed entry rejects that entry only.
 */
data class ProviderDeclaration(
    val packageName: String,
    val rawCapabilities: List<RawCapability>,
    val providerComponent: String?,
    val declaresFirstParty: Boolean,
) {
    /** One raw capability entry: `id|versions|scopes|executionMode|label` (pipe-joined). */
    data class RawCapability(val spec: String)
}

/**
 * Default source backed by [PackageManager]. Fails soft on missing packages (returns null)
 * but never invents data: a package without a declaration has no capabilities.
 */
class ManifestProviderMetadataSource(private val context: Context) : ProviderMetadataSource {

    override fun readDeclaration(packageName: String): ProviderDeclaration? {
        val flags = PackageManager.GET_META_DATA
        val info: PackageInfo = try {
            context.packageManager.getPackageInfo(packageName, flags)
        } catch (e: PackageManager.NameNotFoundException) {
            return null
        }
        val metaData: Bundle = info.applicationInfo?.metaData ?: return null

        val capabilitySpecs = metaData.getString(ProviderMetadataSource.FLUID_CAPABILITIES_KEY)
            ?.split(ENTRY_SEPARATOR)
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?: emptyList()

        return ProviderDeclaration(
            packageName = packageName,
            rawCapabilities = capabilitySpecs.map { ProviderDeclaration.RawCapability(it) },
            providerComponent = metaData.getString(ProviderMetadataSource.PROVIDER_COMPONENT_KEY),
            declaresFirstParty = metaData.getBoolean(ProviderMetadataSource.FIRST_PARTY_KEY),
        )
    }

    override fun signingCertificateSha256(packageName: String): String? {
        return try {
            val signatures = if (android.os.Build.VERSION.SDK_INT >= 28) {
                val info = context.packageManager.getPackageInfo(
                    packageName,
                    PackageManager.GET_SIGNING_CERTIFICATES,
                )
                info.signingInfo?.apkContentsSigners
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(packageName, PackageManager.GET_SIGNATURES).signatures
            }
            signatures?.firstOrNull()?.let { sig -> sha256Hex(sig.toByteArray()) }
        } catch (e: Exception) {
            null
        }
    }

    private fun sha256Hex(bytes: ByteArray): String =
        java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }

    private companion object {
        const val ENTRY_SEPARATOR = ";"
    }
}
