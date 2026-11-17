package app.fluid.capture

/** Lens direction reported by the active camera provider, not inferred from its device model. */
enum class CameraLensFacing {
    BACK,
    FRONT,
    EXTERNAL,
    UNKNOWN,
}

data class CameraResolution(
    val width: Int,
    val height: Int,
) {
    init {
        require(width > 0) { "Camera resolution width must be positive." }
        require(height > 0) { "Camera resolution height must be positive." }
    }

    val pixelCount: Long
        get() = width.toLong() * height.toLong()

    val label: String
        get() = "${width}×${height}"
}

/**
 * The runtime-reported capabilities for one camera ID.
 *
 * Missing metadata is represented as an empty list or false; the UI must not infer a feature
 * simply because a particular device family normally includes it.
 */
data class CameraCapabilities(
    val cameraId: String,
    val lensFacing: CameraLensFacing,
    val hasFlashUnit: Boolean,
    val jpegResolutions: List<CameraResolution>,
    val videoStabilizationModes: Set<Int>,
    val focalLengthsMm: List<Float>,
)

internal object CameraCapabilityPolicy {
    /** Rear-facing is preferred for the initial preview, otherwise preserve provider order. */
    fun defaultCamera(cameras: List<CameraCapabilities>): CameraCapabilities? =
        cameras.firstOrNull { it.lensFacing == CameraLensFacing.BACK }
            ?: cameras.firstOrNull()

    /** De-duplicates and sorts sizes by total pixel count, largest first. */
    fun normalizeResolutions(resolutions: List<CameraResolution>): List<CameraResolution> =
        resolutions
            .distinct()
            .sortedWith(
                compareByDescending<CameraResolution> { it.pixelCount }
                    .thenByDescending { it.width }
                    .thenByDescending { it.height },
            )

    /** Stabilization can only be offered when the runtime reported at least one mode. */
    fun supportsVideoStabilization(modes: Set<Int>): Boolean = modes.any { mode -> mode != 0 }
}
