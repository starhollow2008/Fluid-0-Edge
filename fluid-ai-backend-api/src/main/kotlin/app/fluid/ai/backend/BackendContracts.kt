package app.fluid.ai.backend

import app.fluid.ai.catalog.ArtifactFormat
import app.fluid.ai.catalog.InferenceBackend as CatalogBackend
import app.fluid.ai.catalog.ModelTask

@JvmInline
value class LoadedModelId(val value: String) {
    init {
        require(value.isNotBlank()) { "Loaded model ID must not be blank." }
    }
}

@JvmInline
value class InferenceRequestId(val value: String) {
    init {
        require(value.isNotBlank()) { "Inference request ID must not be blank." }
    }
}

data class BackendDescriptor(
    /** Stable adapter identifier, not an implementation class name or native handle. */
    val id: String,
    val version: String,
    val displayName: String,
) {
    init {
        require(id.matches(Regex("[a-z0-9][a-z0-9._-]{1,63}"))) {
            "Backend ID must be a stable, lowercase identifier."
        }
        require(version.isNotBlank())
        require(displayName.isNotBlank())
    }
}

data class BackendCapabilities(
    val supportedCatalogBackends: Set<CatalogBackend>,
    val supportedArtifactFormats: Set<ArtifactFormat>,
    val supportedTasks: Set<ModelTask>,
    val supportedDeviceFeatures: Set<app.fluid.ai.catalog.DeviceFeature>,
    val supportsStreaming: Boolean,
    val supportsCancellation: Boolean,
    val maxConcurrentRequests: Int,
) {
    init {
        require(maxConcurrentRequests in 1..64)
    }
}

enum class BackendPhase {
    IDLE,
    LOADING,
    READY,
    RUNNING,
    SHUTTING_DOWN,
    CLOSED,
    FAILED,
}

/**
 * Observable, content-free backend state. Request IDs are opaque identifiers; prompts and output
 * text must never be copied into state or telemetry.
 */
data class BackendState(
    val phase: BackendPhase = BackendPhase.IDLE,
    val loadedModels: Set<LoadedModelId> = emptySet(),
    val activeRequestIds: Set<InferenceRequestId> = emptySet(),
    val lastFailureCode: String? = null,
)

enum class CompatibilityCode {
    UNSUPPORTED_CATALOG_BACKEND,
    UNSUPPORTED_ARTIFACT_FORMAT,
    UNSUPPORTED_TASK,
    UNSUPPORTED_DEVICE_FEATURE,
    INVALID_MODEL_METADATA,
}

data class ModelCompatibilityIssue(
    val code: CompatibilityCode,
    /** Short, non-sensitive explanation suitable for diagnostics. */
    val description: String,
)

data class ModelInspection(
    val modelId: String,
    val sourceRevision: String,
    val isSupported: Boolean,
    val supportedTasks: Set<ModelTask>,
    val issues: List<ModelCompatibilityIssue>,
) {
    init {
        require(modelId.isNotBlank())
        require(sourceRevision.isNotBlank())
        require(isSupported == issues.isEmpty()) {
            "Supported inspection results must have no issues, and unsupported results must explain them."
        }
    }
}

data class MemoryEstimateRequest(
    val contextTokens: Int,
    val availableBudgetBytes: Long? = null,
) {
    init {
        require(contextTokens > 0)
        require(availableBudgetBytes == null || availableBudgetBytes > 0L)
    }
}

/**
 * A backend-specific estimate expressed only as byte counts. The backend does not claim that
 * advertised device RAM is wholly available to inference.
 */
data class BackendMemoryEstimate(
    val weightsBytes: Long,
    val kvCacheBytes: Long,
    val runtimeBuffersBytes: Long,
    val safetyHeadroomBytes: Long,
    val estimatedPeakBytes: Long,
    val availableBudgetBytes: Long?,
    val fitsAvailableBudget: Boolean?,
) {
    init {
        require(weightsBytes >= 0L)
        require(kvCacheBytes >= 0L)
        require(runtimeBuffersBytes >= 0L)
        require(safetyHeadroomBytes >= 0L)
        require(estimatedPeakBytes >= 0L)
        require(availableBudgetBytes == null || availableBudgetBytes > 0L)
        require(fitsAvailableBudget == null || availableBudgetBytes != null)
    }
}

enum class ExecutionPreference {
    /** Never request an accelerator, even if one is available. */
    CPU_ONLY,
    /** Prefer a compatible accelerator, but permit a reported CPU fallback. */
    PREFER_ACCELERATOR,
    /** Use the backend's normal deterministic selection policy. */
    AUTOMATIC,
}

enum class ExecutionTarget {
    CPU,
    VULKAN,
    NNAPI,
    GPU,
    NPU,
    OTHER,
}

data class ModelLoadOptions(
    val contextTokens: Int,
    val memoryBudgetBytes: Long? = null,
    val executionPreference: ExecutionPreference = ExecutionPreference.AUTOMATIC,
) {
    init {
        require(contextTokens > 0)
        require(memoryBudgetBytes == null || memoryBudgetBytes > 0L)
    }
}

enum class LoadPhase {
    VALIDATING,
    PREPARING_RUNTIME,
    LOADING_WEIGHTS,
    INITIALIZING_CONTEXT,
    READY,
}

data class LoadProgress(
    val phase: LoadPhase,
    /** Monotonic fraction in the inclusive range 0.0..1.0 for one load operation. */
    val fraction: Float,
    val completedBytes: Long? = null,
    val totalBytes: Long? = null,
) {
    init {
        require(fraction.isFinite() && fraction in 0f..1f)
        require(completedBytes == null || completedBytes >= 0L)
        require(totalBytes == null || totalBytes > 0L)
        require(completedBytes == null || totalBytes != null) {
            "A completed byte count requires a total byte count."
        }
        require(completedBytes == null || completedBytes <= totalBytes!!)
    }
}

data class LoadedModel(
    val id: LoadedModelId,
    val modelId: String,
    val sourceRevision: String,
    /** SHA-256 of the primary weight artifact selected by the adapter. */
    val artifactSha256: String,
    val supportedTasks: Set<ModelTask>,
    val contextTokens: Int,
    /** Explicitly identifies CPU fallback rather than silently labelling it GPU acceleration. */
    val executionTarget: ExecutionTarget,
    val loadedAtEpochMillis: Long,
) {
    init {
        require(modelId.isNotBlank())
        require(sourceRevision.isNotBlank())
        require(artifactSha256.matches(Regex("[0-9a-fA-F]{64}")))
        require(supportedTasks.isNotEmpty())
        require(contextTokens > 0)
        require(loadedAtEpochMillis >= 0L)
    }
}

sealed interface ModelLoadEvent {
    data class Progress(val value: LoadProgress) : ModelLoadEvent
    data class Ready(val model: LoadedModel) : ModelLoadEvent
}

sealed interface InferenceInput {
    data class Text(val value: String) : InferenceInput {
        init {
            require(value.isNotEmpty())
        }
    }
}

data class GenerationOptions(
    val maxOutputTokens: Int,
    val temperature: Float = 0.7f,
    val topP: Float = 0.9f,
    val seed: Long? = null,
    val stopSequences: List<String> = emptyList(),
) {
    init {
        require(maxOutputTokens > 0)
        require(temperature.isFinite() && temperature in 0f..2f)
        require(topP.isFinite() && topP > 0f && topP <= 1f)
        require(stopSequences.none(String::isEmpty))
    }
}

data class InferenceRequest(
    val id: InferenceRequestId,
    val model: LoadedModel,
    val task: ModelTask,
    val input: InferenceInput,
    val options: GenerationOptions,
)

enum class InferenceProgressPhase {
    PREFILL,
    GENERATION,
    FINALIZING,
}

data class InferenceTelemetry(
    val timeToFirstTokenMillis: Long? = null,
    val tokensPerSecond: Double? = null,
    val peakMemoryBytes: Long? = null,
    val promptTokens: Int? = null,
    val generatedTokens: Int? = null,
) {
    init {
        require(timeToFirstTokenMillis == null || timeToFirstTokenMillis >= 0L)
        require(tokensPerSecond == null || (tokensPerSecond.isFinite() && tokensPerSecond >= 0.0))
        require(peakMemoryBytes == null || peakMemoryBytes >= 0L)
        require(promptTokens == null || promptTokens >= 0)
        require(generatedTokens == null || generatedTokens >= 0)
    }
}

enum class InferenceFinishReason {
    END_OF_TURN,
    STOP_SEQUENCE,
    OUTPUT_LIMIT,
    CANCELLED,
}

sealed interface InferenceEvent {
    data class Started(val requestId: InferenceRequestId) : InferenceEvent

    /** sequence starts at zero and increases by one for every text delta in a request. */
    data class TextDelta(
        val requestId: InferenceRequestId,
        val sequence: Int,
        val text: String,
    ) : InferenceEvent {
        init {
            require(sequence >= 0)
            require(text.isNotEmpty())
        }
    }

    data class Progress(
        val requestId: InferenceRequestId,
        val phase: InferenceProgressPhase,
        val fraction: Float?,
    ) : InferenceEvent {
        init {
            require(fraction == null || (fraction.isFinite() && fraction in 0f..1f))
        }
    }

    data class Telemetry(
        val requestId: InferenceRequestId,
        val value: InferenceTelemetry,
    ) : InferenceEvent

    data class Completed(
        val requestId: InferenceRequestId,
        val finishReason: InferenceFinishReason,
        val promptTokens: Int,
        val generatedTokens: Int,
    ) : InferenceEvent {
        init {
            require(promptTokens >= 0)
            require(generatedTokens >= 0)
        }
    }
}

enum class UnloadMode {
    /** Fail with BackendBusyException if the model still has active inference requests. */
    REJECT_IF_BUSY,
    /** Cancel all active requests for this model, await their termination, then release it. */
    CANCEL_ACTIVE_REQUESTS,
}

data class UnloadResult(
    val modelId: LoadedModelId,
    val activeRequestsCancelled: Int,
    val resourcesReleased: Boolean,
) {
    init {
        require(activeRequestsCancelled >= 0)
    }
}

data class CancellationResult(
    val requestId: InferenceRequestId,
    val cancelled: Boolean,
)

data class BackendShutdownResult(
    val unloadedModels: Int,
    val cancelledRequests: Int,
    val cancelledLoads: Int = 0,
) {
    init {
        require(unloadedModels >= 0)
        require(cancelledRequests >= 0)
        require(cancelledLoads >= 0)
    }
}
