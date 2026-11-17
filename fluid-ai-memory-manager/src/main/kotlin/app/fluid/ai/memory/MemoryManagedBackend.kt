package app.fluid.ai.memory

import app.fluid.ai.backend.BackendCapabilities
import app.fluid.ai.backend.BackendDescriptor
import app.fluid.ai.backend.BackendMemoryEstimate
import app.fluid.ai.backend.BackendShutdownResult
import app.fluid.ai.backend.BackendState
import app.fluid.ai.backend.CancellationResult
import app.fluid.ai.backend.InferenceBackend
import app.fluid.ai.backend.InferenceEvent
import app.fluid.ai.backend.InferenceRequest
import app.fluid.ai.backend.InferenceRequestId
import app.fluid.ai.backend.LoadedModel
import app.fluid.ai.backend.MemoryEstimateRequest as BackendMemoryEstimateRequest
import app.fluid.ai.backend.ModelInspection
import app.fluid.ai.backend.ModelLoadEvent
import app.fluid.ai.backend.ModelLoadOptions
import app.fluid.ai.backend.UnloadMode
import app.fluid.ai.backend.UnloadResult
import app.fluid.ai.catalog.ModelManifest
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import java.util.concurrent.ConcurrentHashMap

sealed class MemoryAdmissionException(message: String) : IllegalStateException(message)

class IncompleteMemoryEstimateException(
    val modelId: String,
    val missingComponents: Set<MemoryComponent>,
) : MemoryAdmissionException(
    "Model $modelId cannot be admitted because estimates are missing for: " +
        missingComponents.sortedBy { it.name }.joinToString(),
)

class MemoryBudgetExceededException(
    val modelId: String,
    val requiredBytes: Long,
    val availableBytes: Long,
) : MemoryAdmissionException(
    "Model $modelId requires $requiredBytes additional bytes; only $availableBytes are available.",
)

/**
 * Decorates an inference backend and holds a memory reservation for every loaded model.
 *
 * Admission happens before delegate.loadModel is collected, so an incomplete or over-budget
 * estimate never reaches native/backend allocation. The lease transfers to the loaded model on
 * Ready and remains held through inference until the delegate confirms resources were released.
 */
class MemoryManagedBackend(
    private val delegate: InferenceBackend,
    private val estimator: ModelMemoryEstimator,
    private val reservations: MemoryReservationManager,
    private val snapshotProvider: () -> DeviceMemorySnapshot,
    private val runtimeRequirements: (ModelManifest, ModelLoadOptions) -> RuntimeMemoryRequirements,
) : InferenceBackend {
    override val descriptor: BackendDescriptor
        get() = delegate.descriptor

    override val capabilities: BackendCapabilities
        get() = delegate.capabilities

    override val state: StateFlow<BackendState>
        get() = delegate.state

    private val modelReservations = ConcurrentHashMap<app.fluid.ai.backend.LoadedModelId, MemoryReservation>()

    override suspend fun inspectModel(manifest: ModelManifest): ModelInspection =
        delegate.inspectModel(manifest)

    override suspend fun estimateMemory(
        manifest: ModelManifest,
        request: BackendMemoryEstimateRequest,
    ): BackendMemoryEstimate {
        val options = ModelLoadOptions(
            contextTokens = request.contextTokens,
            memoryBudgetBytes = request.availableBudgetBytes,
        )
        val snapshot = snapshotFor(request.availableBudgetBytes)
        val result = estimator.estimate(
            manifest = manifest,
            request = MemoryEstimateRequest(
                contextTokens = request.contextTokens,
                runtime = runtimeRequirements(manifest, options),
            ),
            device = snapshot,
        )
        val estimate = when (result) {
            is MemoryEstimateResult.Complete -> result.estimate
            is MemoryEstimateResult.Incomplete -> throw IncompleteMemoryEstimateException(
                modelId = manifest.id,
                missingComponents = result.missingComponents,
            )
        }
        val runtimeBytes = Math.addExact(
            Math.addExact(
                Math.addExact(
                    estimate.breakdown.activationBytes,
                    estimate.breakdown.backendBufferBytes,
                ),
                estimate.breakdown.multimodalInputBytes,
            ),
            estimate.breakdown.appWorkingSetBytes,
        )
        return BackendMemoryEstimate(
            weightsBytes = estimate.breakdown.weightsBytes,
            kvCacheBytes = estimate.breakdown.kvCacheBytes,
            runtimeBuffersBytes = runtimeBytes,
            safetyHeadroomBytes = estimate.breakdown.safetyHeadroomBytes,
            estimatedPeakBytes = estimate.breakdown.totalDeviceWorkingSetBytes,
            availableBudgetBytes = estimate.availableBudgetBytes,
            fitsAvailableBudget = estimate.fitsCurrentBudget,
        )
    }

    override fun loadModel(
        manifest: ModelManifest,
        options: ModelLoadOptions,
    ): Flow<ModelLoadEvent> = flow {
        val snapshot = snapshotFor(options.memoryBudgetBytes)
        val estimate = estimator.estimate(
            manifest = manifest,
            request = MemoryEstimateRequest(
                contextTokens = options.contextTokens,
                runtime = runtimeRequirements(manifest, options),
            ),
            device = snapshot,
        )
        val decision = reservations.reserve(estimate, snapshot)
        val reservation = when (decision) {
            is MemoryAdmissionDecision.Reserved -> decision.reservation
            is MemoryAdmissionDecision.Rejected -> when (decision.reason) {
                MemoryAdmissionRejection.INCOMPLETE_ESTIMATE -> throw IncompleteMemoryEstimateException(
                    modelId = manifest.id,
                    missingComponents = decision.missingComponents,
                )
                MemoryAdmissionRejection.INSUFFICIENT_BUDGET -> throw MemoryBudgetExceededException(
                    modelId = manifest.id,
                    requiredBytes = decision.requiredBytes ?: Long.MAX_VALUE,
                    availableBytes = decision.availableBytes,
                )
            }
        }

        var transferredToModel = false
        try {
            delegate.loadModel(manifest, options).collect { event ->
                if (event is ModelLoadEvent.Ready) {
                    val previous = modelReservations.putIfAbsent(event.model.id, reservation)
                    if (previous != null) {
                        throw IllegalStateException(
                            "Backend reused loaded model ID ${event.model.id.value} while its memory lease is active.",
                        )
                    }
                    transferredToModel = true
                }
                emit(event)
            }
        } finally {
            if (!transferredToModel) reservation.close()
        }
    }

    override suspend fun unloadModel(model: LoadedModel, mode: UnloadMode): UnloadResult {
        val result = delegate.unloadModel(model, mode)
        if (result.resourcesReleased) {
            modelReservations.remove(model.id)?.close()
        }
        return result
    }

    override fun stream(request: InferenceRequest): Flow<InferenceEvent> =
        delegate.stream(request)

    override suspend fun cancel(requestId: InferenceRequestId): CancellationResult =
        delegate.cancel(requestId)

    override suspend fun shutdown(): BackendShutdownResult {
        val result = delegate.shutdown()
        modelReservations.values.forEach(MemoryReservation::close)
        modelReservations.clear()
        return result
    }

    private fun snapshotFor(requestBudgetBytes: Long?): DeviceMemorySnapshot {
        val current = snapshotProvider()
        if (requestBudgetBytes == null) return current
        require(requestBudgetBytes > 0L)
        val cap = current.userBudgetBytes?.let { minOf(it, requestBudgetBytes) } ?: requestBudgetBytes
        return current.copy(userBudgetBytes = cap)
    }
}
