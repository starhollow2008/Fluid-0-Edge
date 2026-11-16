package app.fluid.core.service

import app.fluid.core.permissions.CallerIdentity

/**
 * Pure fail-closed binding of the Binder UID to one installed package and its signing identity.
 *
 * PackageManager can return more than one package for a shared UID. In that case the service
 * must not select an arbitrary first entry or accidentally classify a sibling package as Core.
 */
internal object BinderCallerIdentityResolver {
    private val fingerprintPattern = Regex("^[0-9a-f]{64}$")

    fun resolve(
        uid: Int,
        processUid: Int,
        ownPackage: String,
        packagesForUid: Array<out String>?,
        signingCertificateSha256: String?,
    ): CallerIdentity? {
        val packageName = packagesForUid?.singleOrNull()?.takeIf { it.isNotBlank() } ?: return null
        val fingerprint = signingCertificateSha256?.lowercase()
            ?.takeIf(fingerprintPattern::matches)
            ?: return null

        val isProcessUid = uid == processUid
        if (isProcessUid && packageName != ownPackage) return null
        if (!isProcessUid && packageName == ownPackage) return null

        return CallerIdentity(
            uid = uid,
            packageName = packageName,
            signingCertificateSha256 = fingerprint,
            isSelf = isProcessUid && packageName == ownPackage,
        )
    }
}
