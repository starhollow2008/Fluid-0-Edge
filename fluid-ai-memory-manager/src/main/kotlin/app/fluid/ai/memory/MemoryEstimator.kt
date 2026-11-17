package app.fluid.ai.memory

import app.fluid.ai.catalog.ModelManifest
import app.fluid.ai.catalog.ModelManifestValidator
import app.fluid.ai.catalog.ModelModality
import app.fluid.ai.catalog.ModelTask
import java.util.concurrent.atomic.AtomicBoolean

enum class MemoryComponent {
    WEIGHTS,
    KV_CACHE,
    ACTIVATIONS,
    BACKEND_BUFFERS,
    MULTIMODAL_INPUTS,
    APP_WORKING_SET,
    SAFETY_HEADROOM,
}

data class RuntimeMemoryRequirements(
    /** Runtime-specific activation peak for the selected context and batch configuration. */
    val activationBytes: Long?,
    /** Extra runtime buffers beyond the model manifest's baseline runtime overhead. */
    val backendBufferBytes: Long?,
    /** Input tensors/audio frames or other transient modality buffers for this request. */
    val multimodalInputBytes: Long? = null,
) {
    init {
        requireNonNegative(activationBytes, "activationBytes")
        requireNonNegative(backendBufferBytes, "backendBufferBytes")
        requireNonNegative(multimodalInputBytes, "multimodalInputBytes")
    }
}

/**
 * A point-in-time device memory view. [availableSystemBytes] is the system's currently
 * allocatable/reclaimable memory. [appWorkingSetBytes] is subtracted from the device-profile
 * cap, not from availableSystemBytes (which would count the app's existing pages twice).
 */
data class DeviceMemorySnapshot(
    val totalDeviceRamBytes: Long,
    val availableSystemBytes: Long,
    val appWorkingSetBytes: Long,
    val systemReserveBytes: Long,
    /** Maximum fraction of physical RAM Fluid inference may occupy, in permille (350 = 35%). */
    val maxInferencePermille: Int = 500,
    val additionalSafetyHeadroomBytes: Long = 0L,
    val userBudgetBytes: Long? = null,
) {
    init {
        require(totalDeviceRamBytes > 0L)
        require(availableSystemBytes >= 0L)
        require(appWorkingSetBytes >= 0L)
        require(systemReserveBytes >= 0L)
        require(maxInferencePermille in 100..900)
        require(additionalSafetyHeadroomBytes >= 0L)
        require(userBudgetBytes == null || userBudgetBytes > 0L)
    }

    /** Current budget for additional inference allocations, excluding the app's existing PSS. */
    fun inferenceBudgetBytes(): Long {
        val deviceCap = (totalDeviceRamBytes / 1000L) * maxInferencePermille +
            (totalDeviceRamBytes % 1000L) * maxInferencePermille / 1000L
        val deviceRoom = (deviceCap - appWorkingSetBytes).coerceAtLeast(0L)
        val systemRoom = (availableSystemBytes - systemReserveBytes).coerceAtLeast(0L)
        return minOf(deviceRoom, systemRoom, userBudgetBytes ?: Long.MAX_VALUE)
    }
}

data class MemoryEstimateRequest(
    val contextTokens: Int,
    val runtime: RuntimeMemoryRequirements,
) {
    init {
        require(contextTokens > 0)
    }
}

data class MemoryBreakdown(
    val weightsBytes: Long,
    val kvCacheBytes: Long,
    val activationBytes: Long,
    val backendBufferBytes: Long,
    val multimodalInputBytes: Long,
    /** Existing app working set; included in totalDeviceWorkingSetBytes, not re-reserved. */
    val appWorkingSetBytes: Long,
    val safetyHeadroomBytes: Long,
) {
    init {
        listOf(
            weightsBytes, kvCacheBytes, activationBytes, backendBufferBytes,
            multimodalInputBytes, appWorkingSetBytes, safetyHeadroomBytes,
        ).forEach { require(it >= 0L) }
    }

    /** Incremental inference memory that must be reserved before model/backend allocation. */
    val inferenceAllocationBytes: Long
        get() = addExact(
            weightsBytes,
            kvCacheBytes,
            activationBytes,
            backendBufferBytes,
            multimodalInputBytes,
            safetyHeadroomBytes,
        )

    /** App working set plus the requested inference working set. */
    val totalDeviceWorkingSetBytes: Long
        get() = Math.addExact(appWorkingSetBytes, inferenceAllocationBytes)
}

data class MemoryEstimate(
    val modelId: String,
    val contextTokens: Int,
    val breakdown: MemoryBreakdown,
    val availableBudgetBytes: Long,
) {
    val requiredInferenceBytes: Long
        get() = breakdown.inferenceAllocationBytes

    val fitsCurrentBudget: Boolean
        get() = requiredInferenceBytes <= availableBudgetBytes
}

sealed interface MemoryEstimateResult {
    data class Complete(val estimate: MemoryEstimate) : MemoryEstimateResult
    data class Incomplete(
        val modelId: String,
        val missingComponents: Set<MemoryComponent>,
    ) : MemoryEstimateResult {
        init {
            require(missingComponents.isNotEmpty())
        }
    }
}

class MemoryEstimateOverflowException(cause: ArithmeticException) :
    IllegalArgumentException("Memory estimate exceeds the supported byte range.", cause)

class ModelMemoryEstimator {
    /**
     * Builds a conservative, category-level peak estimate. A missing runtime estimate remains
     * unknown; it is never coerced to zero. Text-only models have no multimodal input allocation.
     */
    fun estimate(
        manifest: ModelManifest,
        request: MemoryEstimateRequest,
        device: DeviceMemorySnapshot,
    ): MemoryEstimateResult {
        ModelManifestValidator.requireValid(manifest)
        require(request.contextTokens <= manifest.context.maxContextTokens) {
            "Requested context exceeds the model manifest limit."
        }

        val runtimeNeedsMultimodalBuffer =
            manifest.modalities.any { it != ModelModality.TEXT } ||
                manifest.tasks.any {
                    it in setOf(
                        ModelTask.AUTOMATIC_SPEECH_RECOGNITION,
                        ModelTask.TEXT_TO_SPEECH,
                        ModelTask.IMAGE_GENERATION,
                        ModelTask.VISION,
                        ModelTask.OCR,
                    )
                }

        val missing = buildSet {
            if (request.runtime.activationBytes == null) add(MemoryComponent.ACTIVATIONS)
            if (request.runtime.backendBufferBytes == null) add(MemoryComponent.BACKEND_BUFFERS)
            if (runtimeNeedsMultimodalBuffer && request.runtime.multimodalInputBytes == null) {
                add(MemoryComponent.MULTIMODAL_INPUTS)
            }
        }
        if (missing.isNotEmpty()) {
            return MemoryEstimateResult.Incomplete(manifest.id, missing)
        }

        return try {
            val kvCache = Math.multiplyExact(
                manifest.memory.kvCacheBytesPerToken,
                request.contextTokens.toLong(),
            )
            val baselineBackendBuffers = manifest.memory.runtimeOverheadBytes
            val backendBuffers = Math.addExact(
                baselineBackendBuffers,
                request.runtime.backendBufferBytes!!,
            )
            val headroom = Math.addExact(
                manifest.memory.requiredHeadroomBytes,
                device.additionalSafetyHeadroomBytes,
            )
            val multimodalBytes = request.runtime.multimodalInputBytes ?: 0L

            // Keep the catalog's conservative full-context peak as a floor when estimating
            // that exact context. New category-specific estimates may only raise this floor.
            val categoriesAtRequestedContext = addExact(
                manifest.memory.weightsBytes,
                kvCache,
                request.runtime.activationBytes!!,
                backendBuffers,
                multimodalBytes,
                headroom,
            )
            val declaredFloor = if (
                request.contextTokens == manifest.context.maxContextTokens
            ) {
                manifest.memory.estimatedPeakBytes
            } else {
                0L
            }
            val unallocatedCatalogReserve = (declaredFloor -
                addExact(
                    manifest.memory.weightsBytes,
                    kvCache,
                    request.runtime.activationBytes!!,
                    backendBuffers,
                    multimodalBytes,
                    headroom,
                )).coerceAtLeast(0L)
            val adjustedHeadroom = Math.addExact(headroom, unallocatedCatalogReserve)
            val adjusted = MemoryBreakdown(
                weightsBytes = manifest.memory.weightsBytes,
                kvCacheBytes = kvCache,
                activationBytes = request.runtime.activationBytes!!,
                backendBufferBytes = backendBuffers,
                multimodalInputBytes = multimodalBytes,
                appWorkingSetBytes = device.appWorkingSetBytes,
                safetyHeadroomBytes = adjustedHeadroom,
            )
            // Force checked summation now, so overflow is surfaced at estimate time.
            check(adjusted.inferenceAllocationBytes >= categoriesAtRequestedContext)
            MemoryEstimateResult.Complete(
                MemoryEstimate(
                    modelId = manifest.id,
                    contextTokens = request.contextTokens,
                    breakdown = adjusted,
                    availableBudgetBytes = device.inferenceBudgetBytes(),
                ),
            )
        } catch (error: ArithmeticException) {
            throw MemoryEstimateOverflowException(error)
        }
    }
}

private fun requireNonNegative(value: Long?, name: String) {
    require(value == null || value >= 0L) { "$name must not be negative." }
}

private fun addExact(vararg values: Long): Long {
    var total = 0L
    values.forEach { total = Math.addExact(total, it) }
    return total
}
