package app.fluid.core.service

/**
 * Resolves the expected provider signing fingerprint without allowing release builds
 * to fall back to a fingerprint read from the installed package itself.
 *
 * Release builds trust only the explicit, validated build-time pin map. An absent pin
 * means deny; debug builds may use the installed signing certificate for local development.
 */
internal class ProviderTrustPolicy(
    private val isReleaseBuild: Boolean,
    private val releasePins: Map<String, String>,
    private val debugFingerprintProvider: (String) -> String?,
) {
    fun expectedFingerprint(packageName: String): String? {
        releasePins[packageName]?.let { return it }
        if (isReleaseBuild) return null
        return debugFingerprintProvider(packageName)
    }

    companion object {
        private val packageNamePattern =
            Regex("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)+")
        private val fingerprintPattern = Regex("[0-9a-f]{64}")

        /**
         * Parses the Gradle build field format:
         * package.name=<64-char-lowercase-sha256>[;other.package=<sha256>]
         */
        fun parseReleasePins(encoded: String): Map<String, String> {
            if (encoded.isBlank()) return emptyMap()

            val pins = linkedMapOf<String, String>()
            encoded.split(';').forEach { entry ->
                require(entry.isNotBlank()) { "Empty release certificate pin entry" }
                val separator = entry.indexOf('=')
                require(separator > 0 && separator == entry.lastIndexOf('=')) {
                    "Release certificate pin must use package.name=<SHA-256>"
                }
                val packageName = entry.substring(0, separator)
                val fingerprint = entry.substring(separator + 1).lowercase()
                require(packageNamePattern.matches(packageName)) {
                    "Invalid provider package name: $packageName"
                }
                require(fingerprintPattern.matches(fingerprint)) {
                    "Invalid SHA-256 fingerprint for $packageName"
                }
                require(!pins.containsKey(packageName)) {
                    "Duplicate release certificate pin for $packageName"
                }
                pins[packageName] = fingerprint
            }
            return pins
        }
    }
}

/**
 * Third-party provider identity is pinned at explicit user enablement and read back on every
 * registry refresh. It must never fall back to the currently installed certificate, because
 * doing so would silently trust a replacement package after an update or reinstall.
 */
internal object ThirdPartyProviderPinPolicy {
    private val fingerprintPattern = Regex("^[0-9a-f]{64}$")

    fun expectedFingerprint(
        packageName: String,
        enabledPackages: Set<String>,
        persistedPins: Map<String, String>,
    ): String? {
        if (packageName !in enabledPackages) return null
        return persistedPins[packageName]
            ?.lowercase()
            ?.takeIf(fingerprintPattern::matches)
    }

    /**
     * Captures a pin only on first explicit enablement. Re-enabling a provider must not silently
     * rotate trust to whatever certificate happens to be installed now.
     */
    fun pinOnInitialEnablement(existingPin: String?, observedFingerprint: String): String? {
        if (existingPin != null) {
            return existingPin.lowercase().takeIf(fingerprintPattern::matches)
        }
        return observedFingerprint.lowercase().takeIf(fingerprintPattern::matches)
    }
}
